package de.campusshop.dispatch.repository;

import de.campusshop.dispatch.config.DispatchProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import software.amazon.awssdk.core.ResponseBytes;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.*;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Unit tests for the S3 archive with a mocked {@link S3Client} */
@ExtendWith(MockitoExtension.class)
class S3ManifestArchiveTest {

    private static final String BUCKET = "campusshop-dispatch-manifests";
    private static final String KEY = "manifests/carrier/ref.json";
    private static final byte[] RAW =
            "{ \"carrierInternalNotes\": \"keep me\" }".getBytes(StandardCharsets.UTF_8);

    @Mock
    private S3Client s3;

    private S3ManifestArchive archive;

    @BeforeEach
    void setUp() {
        DispatchProperties properties = new DispatchProperties(
                new DispatchProperties.Archive(BUCKET),
                new DispatchProperties.Shipments("table"),
                new DispatchProperties.Aws("http://localhost:4566", "eu-central-1", "test", "test"));
        archive = new S3ManifestArchive(s3, properties);
    }

    @Test
    void archiveStoresTheExactBytesAsJson() throws Exception {
        archive.archive(KEY, RAW);

        ArgumentCaptor<PutObjectRequest> request = ArgumentCaptor.forClass(PutObjectRequest.class);
        ArgumentCaptor<RequestBody> body = ArgumentCaptor.forClass(RequestBody.class);
        verify(s3).putObject(request.capture(), body.capture());
        assertThat(request.getValue().bucket()).isEqualTo(BUCKET);
        assertThat(request.getValue().key()).isEqualTo(KEY);
        assertThat(request.getValue().contentType()).isEqualTo("application/json");
        try (InputStream in = body.getValue().contentStreamProvider().newStream()) {
            assertThat(in.readAllBytes()).isEqualTo(RAW);
        }
    }

    @Test
    void fetchReturnsTheStoredBytes() {
        when(s3.getObjectAsBytes(any(GetObjectRequest.class)))
                .thenReturn(ResponseBytes.fromByteArray(GetObjectResponse.builder().build(), RAW));

        assertThat(archive.fetch(KEY)).hasValueSatisfying(bytes -> assertThat(bytes).isEqualTo(RAW));
    }

    @Test
    void fetchOfAMissingKeyIsEmpty() {
        when(s3.getObjectAsBytes(any(GetObjectRequest.class)))
                .thenThrow(NoSuchKeyException.builder().message("missing").build());

        assertThat(archive.fetch(KEY)).isEmpty();
    }

    @Test
    void removeDeletesTheObject() {
        archive.remove(KEY);

        ArgumentCaptor<DeleteObjectRequest> request = ArgumentCaptor.forClass(DeleteObjectRequest.class);
        verify(s3).deleteObject(request.capture());
        assertThat(request.getValue().bucket()).isEqualTo(BUCKET);
        assertThat(request.getValue().key()).isEqualTo(KEY);
    }
}
