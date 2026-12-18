/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Restored from upstream LibreOffice Android Office.java
 * (libreoffice-26.2.7.3) + OpenPane v0.1.8 open() convenience.
 */
package org.libreoffice.kit;

import java.nio.ByteBuffer;

public class Office {
    // The native adapter looks up this field by name.
    private final ByteBuffer handle;
    private MessageCallback messageCallback = null;

    public Office(ByteBuffer handle) {
        this.handle = handle;
        bindMessageCallback();
    }

    private native void bindMessageCallback();
    public native String getError();
    private native ByteBuffer documentLoadNative(String url);
    public native void destroy();
    public native void destroyAndExit();
    public native void setDocumentPassword(String url, String pwd);
    public native void setOptionalFeatures(long options);

    public Document documentLoad(String url) {
        ByteBuffer documentHandle = documentLoadNative(url);
        return documentHandle == null ? null : new Document(documentHandle);
    }

    public Document open(String url) {
        return documentLoad(url);
    }

    public void setMessageCallback(MessageCallback messageCallback) {
        this.messageCallback = messageCallback;
    }

    // Invoked through JNI by name+signature; do not rename.
    private void messageRetrievedLOKit(int signalNumber, String payload) {
        if (messageCallback != null) {
            messageCallback.messageRetrieved(signalNumber, payload);
        }
    }

    public interface MessageCallback {
        void messageRetrieved(int signalNumber, String payload);
    }
}
