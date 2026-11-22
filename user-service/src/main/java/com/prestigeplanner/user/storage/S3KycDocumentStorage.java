package com.prestigeplanner.user.storage;

import java.io.InputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import jakarta.annotation.PostConstruct;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.S3Exception;

@Component
public class S3KycDocumentStorage implements KycDocumentStorage {
    private static final Logger log = LoggerFactory.getLogger(S3KycDocumentStorage.class);
    private final S3Client client;
    private final String bucket;

    public S3KycDocumentStorage(S3Client client, @Value("${prestigeplanner.user.storage.bucket}") String bucket) {
        this.client = client;
        this.bucket = bucket;
    }

    @PostConstruct
    public void ensureBucket() {
        try {
            try {
                client.headBucket(request -> request.bucket(bucket));
            } catch (S3Exception ex) {
                if (ex.statusCode() != 404) throw ex;
                client.createBucket(request -> request.bucket(bucket));
            }
        } catch (Exception ex) {
            log.warn("Could not initialize KYC document bucket", ex);
        }
    }

    @Override
    public void put(String key, InputStream stream, String contentType, long size) {
        client.putObject(request -> request.bucket(bucket).key(key).contentType(contentType),
                RequestBody.fromInputStream(stream, size));
    }

    @Override
    public StoredDocument open(String key) {
        ResponseInputStream<GetObjectResponse> stream = client.getObject(request -> request.bucket(bucket).key(key));
        return new StoredDocument(stream, stream.response().contentType(), stream.response().contentLength());
    }

    @Override
    public void delete(String key) {
        client.deleteObject(request -> request.bucket(bucket).key(key));
    }
}
