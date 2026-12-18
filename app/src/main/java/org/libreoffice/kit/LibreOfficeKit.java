/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Adapted from LibreOffice Android's LibreOfficeKit.java under MPL-2.0.
 * https://github.com/LibreOffice/core/tree/libreoffice-26.2.7.3/android/Bootstrap/src/org/libreoffice/kit
 */
package org.libreoffice.kit;

import android.content.Context;
import android.content.res.AssetManager;
import java.io.File;
import java.nio.ByteBuffer;

public class LibreOfficeKit {
    private static final String[] LIBRARIES = {
        "nspr4", "plds4", "plc4", "nssutil3", "freebl3", "sqlite3", "softokn3",
        "nss3", "nssckbi", "nssdbm3", "smime3", "ssl3", "c++_shared", "lo-native-code"
    };

    private LibreOfficeKit() {}

    public static Office start(Context context, File dataDir) {
        for (String library : LIBRARIES) {
            System.loadLibrary(library);
        }
        putenv("PDFIMPORT_RESOLUTION_DPI=160");
        putenv("LOK_HOST_ALLOWLIST=a^");
        putenv("LOK_ALLOWED_EXTREF_PATHS=");
        if (!initializeNative(dataDir.getAbsolutePath(), context.getCacheDir().getAbsolutePath(),
                context.getPackageResourcePath(), context.getAssets())) {
            throw new IllegalStateException("LibreOfficeKit bootstrap failed");
        }
        ByteBuffer handle = getLibreOfficeKitHandle();
        if (handle == null) {
            throw new IllegalStateException("LibreOfficeKit is unavailable");
        }
        return new Office(handle);
    }

    private static native boolean initializeNative(String dataDir, String cacheDir, String apkFile, AssetManager assets);
    private static native ByteBuffer getLibreOfficeKitHandle();
    private static native void putenv(String value);
}
