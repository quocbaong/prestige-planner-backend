package com.prestigeplanner.user.storage;

import java.io.ByteArrayInputStream;
import java.io.InputStream;

public interface KycDocumentStorage {
    void put(String key, InputStream stream, String contentType, long size);

    default void put(String key, byte[] bytes, String contentType) {
        put(key, new ByteArrayInputStream(bytes), contentType, bytes.length);
    }

    StoredDocument open(String key);

    void delete(String key);

    record StoredDocument(InputStream stream, String contentType, long length) implements AutoCloseable {
        @Override
        public void close() throws java.io.IOException {
            stream.close();
        }
    }
}
