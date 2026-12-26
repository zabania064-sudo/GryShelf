package com.grimm.gryshelf

// PDF encryption + PKI via PdfBox-Android 2.0.27.0 and BouncyCastle
// 1.78.1 (bcprov/bcpkix/bcutil-jdk18on, size accepted by Grimm).
// Pure JVM (no Android imports) so the whole surface is unit-testable
// on a desktop JVM against the same jars that ship in the APK.
//
// What this provides:
//  - open password-protected PDFs (user or owner password, AES-256 R6
//    and legacy RC4/AES revisions PdfBox understands)
//  - open public-key (certificate) encrypted PDFs with a PKCS#12
//    identity, and encrypt a PDF for a recipient certificate
//  - set/change/remove password protection with access permissions
//  - digital signature (detached CMS/PKCS#7, adbe.pkcs7.detached)
//    with a PKCS#12 identity, saved incrementally
//  - verify existing signatures: CMS digest/signature validity,
//    signer certificate, signing time, whole-file coverage
//  - create a self-signed RSA identity (.p12) and export its
//    certificate (.cer PEM) for sharing as a recipient
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.encryption.PublicKeyProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.encryption.PublicKeyRecipient
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.interactive.digitalsignature.PDSignature
import com.tom_roush.pdfbox.pdmodel.interactive.digitalsignature.SignatureInterface
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.KeyUsage
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo
import org.bouncycastle.cert.X509v3CertificateBuilder
import org.bouncycastle.cert.jcajce.JcaCertStore
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cms.CMSProcessableByteArray
import org.bouncycastle.cms.CMSSignedData
import org.bouncycastle.cms.CMSSignedDataGenerator
import org.bouncycastle.cms.jcajce.JcaSignerInfoGeneratorBuilder
import org.bouncycastle.cms.jcajce.JcaSimpleSignerInfoVerifierBuilder
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.bouncycastle.operator.jcajce.JcaDigestCalculatorProviderBuilder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Security
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.Calendar
import java.util.Date

object PdfSecurity {

    @Volatile private var providerReady = false

    /** Android ships a stripped BC under the same provider name and
     *  package; replace it with the bundled full provider so CMS/PKIX
     *  classes resolve consistently. Idempotent. */
    fun ensureProvider() {
        if (providerReady) return
        synchronized(this) {
            if (providerReady) return
            try { Security.removeProvider(BouncyCastleProvider.PROVIDER_NAME) }
            catch (_: Throwable) {}
            Security.insertProviderAt(BouncyCastleProvider(), 1)
            providerReady = true
        }
    }

    /** Credentials held only in memory for the editing session.
     *  Never persisted, never logged. */
    class Credentials(
        val password: String? = null,
        val keyStoreBytes: ByteArray? = null,
        val keyStorePassword: String? = null,
    ) {
        val hasAny: Boolean get() = !password.isNullOrEmpty() || keyStoreBytes != null
    }

    /** Load honoring credentials. Throws InvalidPasswordException
     *  when the document is encrypted and credentials are missing or
     *  wrong (password and certificate encryption both surface this
     *  way from PdfBox), so the UI can prompt and retry. */
    fun load(file: File, creds: Credentials?): PDDocument {
        ensureProvider()
        val ks = creds?.keyStoreBytes
        return if (ks != null) {
            // PdfBox load(file, password, keyStore, alias): the
            // password doubles as the PKCS#12 password and the 4th
            // argument is the key alias, not a second password.
            val alias = try {
                loadIdentity(ks, creds.keyStorePassword ?: "").alias
            } catch (t: Throwable) { null }
            PDDocument.load(file, creds.keyStorePassword ?: "",
                ByteArrayInputStream(ks), alias)
        } else {
            PDDocument.load(file, creds?.password ?: "")
        }
    }

    /** True when the file needs credentials we do not have (yet).
     *  Other load failures (corrupt file) return false and are left
     *  for the normal error path. */
    fun needsCredentials(file: File, creds: Credentials?): Boolean {
        return try {
            load(file, creds).use { false }
        } catch (e: InvalidPasswordException) {
            true
        } catch (t: Throwable) {
            // PdfBox wraps some public-key failures; a wrong/missing
            // identity on an encrypted file can arrive as IOException
            // mentioning the keystore or password.
            val m = (t.message ?: "").lowercase()
            (m.contains("password") || m.contains("keystore") ||
                m.contains("decryption material") || m.contains("recipient"))
        }
    }

    data class Info(
        val encrypted: Boolean,
        val filter: String,
        val version: Int,
        val revision: Int,
        val keyLength: Int,
        val ownerAccess: Boolean,
        val canModify: Boolean,
        val canPrint: Boolean,
        val canExtract: Boolean,
        val canAnnotate: Boolean,
        val canFillForm: Boolean,
        val signatureCount: Int,
    ) {
        fun describe(): String {
            if (!encrypted) return "Not encrypted. Signatures: $signatureCount."
            val kind = when (filter) {
                "Standard" -> "password"
                "Adobe.PubSec", "PubSec" -> "certificate (public-key)"
                else -> filter.ifBlank { "unknown" }
            }
            val bits = if (keyLength > 0) "$keyLength-bit, " else ""
            val access = if (ownerAccess) "owner access (full)"
                else "restricted access" +
                    (if (canModify) ", modify allowed" else ", modify not allowed") +
                    (if (canPrint) ", print allowed" else ", print not allowed") +
                    (if (canExtract) ", copy allowed" else ", copy not allowed")
            return "Encrypted ($kind, ${bits}V$version R$revision), $access. " +
                "Signatures: $signatureCount."
        }
    }

    fun info(doc: PDDocument): Info {
        val enc = doc.encryption
        val perm = doc.currentAccessPermission
        return Info(
            encrypted = doc.isEncrypted,
            filter = enc?.filter ?: "",
            version = enc?.version ?: 0,
            revision = enc?.revision ?: 0,
            keyLength = enc?.length ?: 0,
            ownerAccess = perm?.isOwnerPermission ?: true,
            canModify = perm?.canModify() ?: true,
            canPrint = perm?.canPrint() ?: true,
            canExtract = perm?.canExtractContent() ?: true,
            canAnnotate = perm?.canModifyAnnotations() ?: true,
            canFillForm = perm?.canFillInForm() ?: true,
            signatureCount = try { doc.signatureDictionaries.size } catch (_: Throwable) { 0 },
        )
    }

    /** Password protection, AES-256 (V5/R6) by default. An empty
     *  user password with an owner password means: opens freely,
     *  permissions enforced until the owner password is given. */
    fun protectWithPassword(
        doc: PDDocument, userPassword: String, ownerPassword: String,
        permissions: AccessPermission, keyLength: Int = 256,
    ) {
        ensureProvider()
        require(ownerPassword.isNotEmpty()) { "Owner password must not be empty" }
        val policy = StandardProtectionPolicy(ownerPassword, userPassword, permissions)
        policy.encryptionKeyLength = keyLength
        policy.isPreferAES = true
        doc.protect(policy)
    }

    fun removeProtection(doc: PDDocument) {
        doc.setAllSecurityToBeRemoved(true)
    }

    /** Parse an X.509 certificate from DER (.cer/.crt) or PEM bytes. */
    fun parseCertificate(bytes: ByteArray): X509Certificate {
        ensureProvider()
        val cf = CertificateFactory.getInstance("X.509", "BC")
        val cert = cf.generateCertificate(ByteArrayInputStream(bytes))
            ?: throw IllegalArgumentException("No certificate found in that file")
        return cert as X509Certificate
    }

    /** Encrypt so only the holder of the recipient certificate's
     *  private key (their .p12 identity) can open it. RSA recipient
     *  certificates only: PDF public-key security uses RSA key
     *  transport, an EC certificate cannot be a recipient. */
    fun protectForRecipient(
        doc: PDDocument, recipientCert: X509Certificate,
        permissions: AccessPermission, keyLength: Int = 256,
    ) {
        ensureProvider()
        require(recipientCert.publicKey.algorithm.equals("RSA", ignoreCase = true)) {
            "Recipient certificate must be RSA (this one is " +
                "${recipientCert.publicKey.algorithm}); PDF certificate " +
                "encryption cannot use EC keys"
        }
        val recipient = PublicKeyRecipient().apply {
            x509 = recipientCert
            permission = permissions
        }
        val policy = PublicKeyProtectionPolicy().apply {
            addRecipient(recipient)
            encryptionKeyLength = keyLength
            isPreferAES = true
        }
        doc.protect(policy)
    }

    // ---------- PKCS#12 identity ----------

    class Identity(
        val alias: String,
        val privateKey: PrivateKey,
        val certificate: X509Certificate,
        val chain: List<X509Certificate>,
    ) {
        val subject: String get() = certificate.subjectX500Principal.name
        val issuer: String get() = certificate.issuerX500Principal.name
        val selfSigned: Boolean get() = subject == issuer
        val notAfter: Date get() = certificate.notAfter
        val fingerprintSha256: String get() =
            MessageDigest.getInstance("SHA-256").digest(certificate.encoded)
                .joinToString(":") { "%02X".format(it) }
        fun describe(): String =
            "$subject\nIssuer: $issuer" +
                (if (selfSigned) " (self-signed)" else "") +
                "\nExpires: $notAfter\nSHA-256: $fingerprintSha256"
    }

    fun loadIdentity(p12Bytes: ByteArray, password: String): Identity {
        ensureProvider()
        val ks = KeyStore.getInstance("PKCS12", "BC")
        ks.load(ByteArrayInputStream(p12Bytes), password.toCharArray())
        val aliases = ks.aliases().toList()
        val alias = aliases.firstOrNull { ks.isKeyEntry(it) }
            ?: throw IllegalArgumentException(
                "That PKCS#12 file holds no private key (certificate only?)")
        val key = ks.getKey(alias, password.toCharArray()) as? PrivateKey
            ?: throw IllegalArgumentException("Could not read the private key from that identity")
        val chain = (ks.getCertificateChain(alias)?.toList()
            ?: listOfNotNull(ks.getCertificate(alias)))
            .filterIsInstance<X509Certificate>()
        val cert = chain.firstOrNull()
            ?: throw IllegalArgumentException("That identity has no certificate")
        return Identity(alias, key, cert, chain)
    }

    /** Create a self-signed RSA-2048 identity as PKCS#12 bytes.
     *  The caller delivers it through SAF; the password is the only
     *  protection on the private key, so it must be non-trivial. */
    fun createIdentity(commonName: String, password: String, years: Int = 5): ByteArray {
        ensureProvider()
        require(commonName.isNotBlank()) { "Name must not be blank" }
        require(password.length >= 8) { "Identity password needs at least 8 characters" }
        val kpg = KeyPairGenerator.getInstance("RSA", "BC")
        kpg.initialize(2048, SecureRandom())
        val pair = kpg.generateKeyPair()
        val now = System.currentTimeMillis()
        val notBefore = Date(now - 60_000)
        val notAfter = Date(now + years.coerceIn(1, 30).toLong() * 365L * 24 * 3600 * 1000)
        val name = X500Name("CN=" + escapeDn(commonName.trim()))
        val serial = BigInteger(64, SecureRandom()).abs().add(BigInteger.ONE)
        val builder = X509v3CertificateBuilder(
            name, serial, notBefore, notAfter, name,
            SubjectPublicKeyInfo.getInstance(pair.public.encoded))
        builder.addExtension(Extension.basicConstraints, true, BasicConstraints(false))
        builder.addExtension(Extension.keyUsage, true, KeyUsage(
            KeyUsage.digitalSignature or KeyUsage.nonRepudiation or
                KeyUsage.keyEncipherment or KeyUsage.dataEncipherment))
        val signer = JcaContentSignerBuilder("SHA256withRSA")
            .setProvider("BC").build(pair.private)
        val cert = JcaX509CertificateConverter().setProvider("BC")
            .getCertificate(builder.build(signer))
        val ks = KeyStore.getInstance("PKCS12", "BC")
        ks.load(null, null)
        ks.setKeyEntry("gryshelf", pair.private, password.toCharArray(), arrayOf(cert))
        val out = ByteArrayOutputStream()
        ks.store(out, password.toCharArray())
        return out.toByteArray()
    }

    private fun escapeDn(value: String): String =
        value.replace("\\", "\\\\").replace(",", "\\,").replace("=", "\\=")
            .replace("+", "\\+").replace("\"", "\\\"")
            .replace("<", "\\<").replace(">", "\\>").replace(";", "\\;")

    fun certificatePem(cert: X509Certificate): String {
        val b64 = Base64.getMimeEncoder(64, "\n".toByteArray())
            .encodeToString(cert.encoded)
        return "-----BEGIN CERTIFICATE-----\n$b64\n-----END CERTIFICATE-----\n"
    }

    // ---------- Digital signature ----------

    /** Sign incrementally: existing content and earlier signatures
     *  stay byte-identical, the signature covers the whole file as
     *  written. Writes to [out]; the caller owns atomic replace. */
    fun sign(
        doc: PDDocument, identity: Identity,
        name: String, reason: String, location: String,
        out: OutputStream,
    ) {
        ensureProvider()
        val signature = PDSignature().apply {
            setFilter(PDSignature.FILTER_ADOBE_PPKLITE)
            setSubFilter(PDSignature.SUBFILTER_ADBE_PKCS7_DETACHED)
            setName(name.ifBlank { identity.subject })
            if (reason.isNotBlank()) setReason(reason)
            if (location.isNotBlank()) setLocation(location)
            setSignDate(Calendar.getInstance())
        }
        val signer = SignatureInterface { content: InputStream ->
            cmsSign(content.readBytes(), identity)
        }
        doc.addSignature(signature, signer)
        doc.saveIncremental(out)
    }

    private fun cmsSign(content: ByteArray, identity: Identity): ByteArray {
        val algorithm = when (identity.privateKey.algorithm.uppercase()) {
            "EC" -> "SHA256withECDSA"
            "DSA" -> "SHA256withDSA"
            else -> "SHA256withRSA"
        }
        val gen = CMSSignedDataGenerator()
        val signerInfo = JcaSignerInfoGeneratorBuilder(
            JcaDigestCalculatorProviderBuilder().setProvider("BC").build())
            .build(
                JcaContentSignerBuilder(algorithm).setProvider("BC")
                    .build(identity.privateKey),
                identity.certificate)
        gen.addSignerInfoGenerator(signerInfo)
        gen.addCertificates(JcaCertStore(identity.chain))
        val signed = gen.generate(CMSProcessableByteArray(content), false)
        return signed.encoded
    }

    data class SignatureReport(
        val name: String,
        val reason: String,
        val location: String,
        val signDate: Date?,
        val signerSubject: String,
        val issuer: String,
        val selfSigned: Boolean,
        val certExpires: Date?,
        val digestValid: Boolean,
        val coversWholeFile: Boolean,
        val error: String?,
    ) {
        fun describe(): String {
            val head = name.ifBlank { signerSubject.ifBlank { "Unnamed signer" } }
            val validity = when {
                error != null -> "INVALID: $error"
                digestValid -> "signature valid, content unchanged since signing"
                else -> "INVALID: content changed after signing"
            }
            val cover = if (coversWholeFile) "covers whole file"
                else "does NOT cover later additions to the file"
            val trust = if (selfSigned)
                "self-signed certificate (identity not vouched by a CA)"
                else "issued by $issuer"
            return "$head: $validity; $cover; $trust" +
                (signDate?.let { "; signed $it" } ?: "") +
                (if (reason.isNotBlank()) "; reason: $reason" else "") +
                (if (location.isNotBlank()) "; location: $location" else "")
        }
    }

    /** Verify every signature dictionary in the file. A signature is
     *  digest-valid when the CMS messageDigest matches the byte-range
     *  content and the signer signature verifies against the embedded
     *  certificate. Certificate trust (CA chain) is reported, not
     *  judged: a self-signed identity is valid but unvouched. */
    fun verifySignatures(file: File, creds: Credentials?): List<SignatureReport> {
        ensureProvider()
        val fileBytes = file.readBytes()
        return load(file, creds).use { doc ->
            doc.signatureDictionaries.map { sig ->
                var signerSubject = ""
                var issuer = ""
                var selfSigned = false
                var certExpires: Date? = null
                var digestValid = false
                var error: String? = null
                try {
                    val contents = sig.getContents(fileBytes)
                    val signedContent = sig.getSignedContent(fileBytes)
                    val cms = CMSSignedData(
                        CMSProcessableByteArray(signedContent), contents)
                    val signer = cms.signerInfos.signers.firstOrNull()
                        ?: throw IllegalStateException("no signer in CMS data")
                    val certHolder = cms.certificates.getMatches(
                        object : org.bouncycastle.util.Selector<
                            org.bouncycastle.cert.X509CertificateHolder> {
                            override fun match(
                                holder: org.bouncycastle.cert.X509CertificateHolder,
                            ): Boolean = signer.sid.match(holder)
                            override fun clone(): Any = this
                        }).firstOrNull()
                        ?: throw IllegalStateException("signer certificate not embedded")
                    val cert = JcaX509CertificateConverter().setProvider("BC")
                        .getCertificate(certHolder)
                    signerSubject = cert.subjectX500Principal.name
                    issuer = cert.issuerX500Principal.name
                    selfSigned = signerSubject == issuer
                    certExpires = cert.notAfter
                    digestValid = signer.verify(
                        JcaSimpleSignerInfoVerifierBuilder().setProvider("BC")
                            .build(certHolder))
                    if (!digestValid) error = "digest/signature mismatch"
                } catch (t: Throwable) {
                    error = t.message ?: t.javaClass.simpleName
                }
                val range = sig.byteRange
                val covers = range != null && range.size == 4 &&
                    range[0] == 0 &&
                    (range[2].toLong() + range[3].toLong()) >= fileBytes.size - 1L
                SignatureReport(
                    name = sig.name ?: "",
                    reason = sig.reason ?: "",
                    location = sig.location ?: "",
                    signDate = sig.signDate?.time,
                    signerSubject = signerSubject,
                    issuer = issuer,
                    selfSigned = selfSigned,
                    certExpires = certExpires,
                    digestValid = digestValid,
                    coversWholeFile = covers,
                    error = if (digestValid) null else error,
                )
            }
        }
    }
}
