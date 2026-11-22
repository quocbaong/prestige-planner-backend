package com.prestigeplanner.user.storage;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.concurrent.ConcurrentHashMap;

public class InMemoryKycDocumentStorage implements KycDocumentStorage {
    private record Entry(byte[] bytes, String contentType) {}
    private final Map<String, Entry> documents = new ConcurrentHashMap<>();

    @Override
    public void put(String key, InputStream stream, String contentType, long size) {
        try {
            byte[] bytes = stream.readAllBytes();
            if (bytes.length != size) throw new IllegalArgumentException("Document size does not match stream");
            documents.put(key, new Entry(bytes, contentType));
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    @Override
    public StoredDocument open(String key) {
        Entry entry = documents.get(key);
        if (entry == null) throw new NoSuchElementException(key);
        return new StoredDocument(new ByteArrayInputStream(entry.bytes()), entry.contentType(), entry.bytes().length);
    }

    @Override
    public void delete(String key) {
        documents.remove(key);
    }
}
