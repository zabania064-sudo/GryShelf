package com.grimm.gryshelf

// JVM test for PdfSecurity (encryption + PKI) against the exact jars
// that ship in the APK. PdfBox-Android classes need three tiny
// android.* stubs on a desktop JVM (util.Log, graphics.Paint/Path/
// RectF/Matrix/PointF) and the AAR assets dir on the classpath for
// AFM font metrics. Run:
//   unzip libs/pdfbox-android-2.0.27.0.aar -d /tmp/pdfbox
//   kotlinc -cp /tmp/pdfbox/classes.jar:libs/bcprov-jdk18on-1.78.1.jar:\
//     libs/bcpkix-jdk18on-1.78.1.jar:libs/bcutil-jdk18on-1.78.1.jar \
//     -d /tmp/pdftest-classes \
//     app/src/main/java/com/grimm/gryshelf/PdfSecurity.kt \
//     fixtures/pdf_security_test.kt
//   java -cp /tmp/pdftest-stubs:/tmp/pdftest-classes:/tmp/pdfbox/classes.jar:\
//     /tmp/pdfbox/assets:libs/bcprov-jdk18on-1.78.1.jar:\
//     libs/bcpkix-jdk18on-1.78.1.jar:libs/bcutil-jdk18on-1.78.1.jar:\
//     <kotlin-stdlib.jar> com.grimm.gryshelf.Pdf_security_testKt
// Covers: AES-256 password protect (user restricted / owner full),
// wrong-password rejection, incremental save preserving encryption,
// remove protection, self-signed identity create/load, PEM/DER cert
// parse, public-key (certificate) encryption round-trip, CMS sign +
// verify, tamper detection, sign-while-encrypted.

import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.File
import java.io.FileOutputStream

var failures = 0
fun check(name: String, cond: Boolean, extra: String = "") {
    println((if (cond) "PASS " else "FAIL ") + name + if (extra.isNotEmpty()) " :: $extra" else "")
    if (!cond) failures++
}

fun makePdf(file: File) {
    PDDocument().use { doc ->
        val page = PDPage()
        doc.addPage(page)
        PDPageContentStream(doc, page).use { cs ->
            cs.beginText(); cs.setFont(PDType1Font.HELVETICA, 18f)
            cs.newLineAtOffset(72f, 720f); cs.showText("GryShelf security fixture")
            cs.endText()
        }
        doc.save(file)
    }
}

fun textOf(file: File, creds: PdfSecurity.Credentials?): String =
    PdfSecurity.load(file, creds).use { PDFTextStripper().getText(it) }

fun main() {
    val dir = File("/tmp/pdftest/out").apply { mkdirs() }
    val plain = File(dir, "plain.pdf"); makePdf(plain)
    check("plain opens, not encrypted",
        PdfSecurity.load(plain, null).use { !it.isEncrypted })
    check("plain needs no credentials", !PdfSecurity.needsCredentials(plain, null))

    // --- password protection AES-256 ---
    val enc = File(dir, "enc.pdf")
    PdfSecurity.load(plain, null).use { doc ->
        val perm = AccessPermission().apply {
            setCanModify(false); setCanExtractContent(false); setCanPrint(true)
        }
        PdfSecurity.protectWithPassword(doc, "userpass", "ownerpass", perm)
        doc.save(enc)
    }
    check("encrypted needs credentials", PdfSecurity.needsCredentials(enc, null))
    check("wrong password rejected", try {
        PdfSecurity.load(enc, PdfSecurity.Credentials(password = "nope")).use { false }
    } catch (e: InvalidPasswordException) { true })
    val userInfo = PdfSecurity.load(enc, PdfSecurity.Credentials(password = "userpass"))
        .use { PdfSecurity.info(it) }
    println("  user info: " + userInfo.describe())
    check("user pw opens AES-256", userInfo.encrypted && userInfo.keyLength == 256,
        "V${userInfo.version} R${userInfo.revision} len=${userInfo.keyLength}")
    check("user pw restricted", !userInfo.ownerAccess && !userInfo.canModify && userInfo.canPrint)
    val ownerInfo = PdfSecurity.load(enc, PdfSecurity.Credentials(password = "ownerpass"))
        .use { PdfSecurity.info(it) }
    check("owner pw full access", ownerInfo.ownerAccess && ownerInfo.canModify)
    check("text readable with user pw",
        textOf(enc, PdfSecurity.Credentials(password = "userpass")).contains("security fixture"))

    // save while encrypted: does protection survive a plain save?
    val resaved = File(dir, "enc-resaved.pdf")
    PdfSecurity.load(enc, PdfSecurity.Credentials(password = "ownerpass")).use { doc ->
        java.io.FileOutputStream(resaved).use { doc.saveIncremental(it) }
    }
    println("  resaved encrypted=" +
        PdfSecurity.load(resaved, PdfSecurity.Credentials(password = "ownerpass"))
            .use { it.isEncrypted } +
        " needsCreds=" + PdfSecurity.needsCredentials(resaved, null))

    // --- remove protection ---
    val dec = File(dir, "dec.pdf")
    PdfSecurity.load(enc, PdfSecurity.Credentials(password = "ownerpass")).use { doc ->
        PdfSecurity.removeProtection(doc)
        doc.save(dec)
    }
    check("decrypted opens without password",
        !PdfSecurity.needsCredentials(dec, null) &&
            textOf(dec, null).contains("security fixture"))

    // --- identity creation ---
    val p12 = PdfSecurity.createIdentity("Vince J. Test", "identity-pass-1")
    File(dir, "identity.p12").writeBytes(p12)
    val identity = PdfSecurity.loadIdentity(p12, "identity-pass-1")
    println("  identity: " + identity.describe().replace("\n", " | "))
    check("identity self-signed RSA", identity.selfSigned &&
        identity.certificate.publicKey.algorithm == "RSA")
    check("identity wrong password rejected", try {
        PdfSecurity.loadIdentity(p12, "wrong-pass"); false
    } catch (t: Throwable) { true })
    val pem = PdfSecurity.certificatePem(identity.certificate)
    File(dir, "identity.cer.pem").writeText(pem)
    val parsed = PdfSecurity.parseCertificate(pem.toByteArray())
    check("PEM cert round-trips", parsed.encoded.contentEquals(identity.certificate.encoded))
    val parsedDer = PdfSecurity.parseCertificate(identity.certificate.encoded)
    check("DER cert parses", parsedDer.subjectX500Principal == identity.certificate.subjectX500Principal)

    // --- public-key encryption ---
    val pubEnc = File(dir, "pubenc.pdf")
    PdfSecurity.load(plain, null).use { doc ->
        PdfSecurity.protectForRecipient(doc, parsed, AccessPermission())
        doc.save(pubEnc)
    }
    check("pubkey-encrypted needs credentials", PdfSecurity.needsCredentials(pubEnc, null))
    check("pubkey-encrypted rejects plain password", try {
        PdfSecurity.load(pubEnc, PdfSecurity.Credentials(password = "userpass")).use { false }
    } catch (t: Throwable) { true })
    val pubInfo = PdfSecurity.load(pubEnc, PdfSecurity.Credentials(
        keyStoreBytes = p12, keyStorePassword = "identity-pass-1"))
        .use { PdfSecurity.info(it) }
    println("  pubkey info: " + pubInfo.describe())
    check("pubkey opens with identity", pubInfo.encrypted && pubInfo.filter.contains("PubSec"))
    check("pubkey text readable", textOf(pubEnc, PdfSecurity.Credentials(
        keyStoreBytes = p12, keyStorePassword = "identity-pass-1"))
        .contains("security fixture"))

    // --- digital signature ---
    val signed = File(dir, "signed.pdf")
    PdfSecurity.load(plain, null).use { doc ->
        FileOutputStream(signed).use { out ->
            PdfSecurity.sign(doc, identity, "Vince J. Test", "Approval", "Cebu", out)
        }
    }
    val reports = PdfSecurity.verifySignatures(signed, null)
    reports.forEach { println("  sig: " + it.describe()) }
    check("one signature", reports.size == 1)
    check("signature valid + covers whole file",
        reports[0].digestValid && reports[0].coversWholeFile && reports[0].error == null)
    check("signer is identity", reports[0].signerSubject.contains("Vince J. Test"))

    // tamper: flip a byte inside signed content region (early file)
    val tampered = File(dir, "signed-tampered.pdf")
    val bytes = signed.readBytes()
    val idx = String(bytes, Charsets.ISO_8859_1).indexOf("MediaBox")
    check("fixture text locatable for tamper", idx > 0, "idx=$idx")
    if (idx > 0) {
        bytes[idx] = 'X'.code.toByte()
        tampered.writeBytes(bytes)
        val treports = try { PdfSecurity.verifySignatures(tampered, null) }
            catch (t: Throwable) { println("  tamper verify threw: ${t.message}"); emptyList() }
        treports.forEach { println("  tampered sig: " + it.describe()) }
        check("tampering detected", treports.isNotEmpty() && !treports[0].digestValid)
    }

    // sign an encrypted doc (owner access) and verify with password
    val encSigned = File(dir, "enc-signed.pdf")
    PdfSecurity.load(enc, PdfSecurity.Credentials(password = "ownerpass")).use { doc ->
        FileOutputStream(encSigned).use { out ->
            PdfSecurity.sign(doc, identity, "Vince J. Test", "", "", out)
        }
    }
    val esReports = PdfSecurity.verifySignatures(encSigned,
        PdfSecurity.Credentials(password = "ownerpass"))
    esReports.forEach { println("  enc sig: " + it.describe()) }
    check("encrypted+sign verifies", esReports.size == 1 && esReports[0].digestValid)

    println(if (failures == 0) "ALL PASS" else "$failures FAILURES")
    if (failures > 0) kotlin.system.exitProcess(1)
}
