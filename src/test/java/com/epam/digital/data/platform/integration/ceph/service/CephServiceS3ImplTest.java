
/*
 * Copyright 2021 EPAM Systems.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *    https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.epam.digital.data.platform.integration.ceph.service;

import com.epam.digital.data.platform.integration.ceph.exception.CephCommunicationException;
import com.epam.digital.data.platform.integration.ceph.exception.MisconfigurationException;
import com.epam.digital.data.platform.integration.ceph.service.impl.CephServiceS3Impl;
import com.epam.digital.data.platform.integration.ceph.wrapper.Sha256DigestCalculatingInputStream;
import lombok.SneakyThrows;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import java.security.MessageDigest;
import java.util.HexFormat;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.CopyObjectRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectsRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.HeadBucketResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Response;
import software.amazon.awssdk.services.s3.model.NoSuchBucketException;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.model.S3Object;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.IOException;
import java.util.Base64;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CephServiceS3ImplTest {

  @Mock
  private S3Client s3Client;

  private CephServiceS3Impl cephServiceS3;

  @BeforeEach
  public void before() {
    cephServiceS3 = new CephServiceS3Impl(s3Client, true);
  }

  @Test
  void readContentFromNonExistingBucket() {
    var bucketName = "bucket";
    var contentKey = "key";

    when(s3Client.headBucket(any(HeadBucketRequest.class)))
        .thenThrow(NoSuchBucketException.builder().statusCode(404).build());

    var ex = assertThrows(MisconfigurationException.class,
        () -> cephServiceS3.getAsString(bucketName, contentKey));
    assertThat(ex.getMessage()).isEqualTo(String.format("Bucket %s hasn't found", bucketName));
  }

  @Test
  void readContentFromForbiddenBucket() {
    var bucketName = "bucket";
    var contentKey = "key";

    when(s3Client.headBucket(any(HeadBucketRequest.class)))
        .thenThrow(S3Exception.builder().statusCode(403).build());

    var ex = assertThrows(MisconfigurationException.class,
        () -> cephServiceS3.getAsString(bucketName, contentKey));
    assertThat(ex.getMessage()).isEqualTo(String.format("Bucket %s is not accessible", bucketName));
  }

  @Test
  void readContentWithCommunicationIssues() {
    var bucketName = "bucket";
    var contentKey = "key";

    when(s3Client.headBucket(any(HeadBucketRequest.class))).thenThrow(new RuntimeException());

    assertThrows(CephCommunicationException.class,
        () -> cephServiceS3.getAsString(bucketName, contentKey));
  }

  @Test
  void readContentAsString() {
    var bucketName = "bucket";
    var contentKey = "key";
    var content = "test";

    when(s3Client.headBucket(any(HeadBucketRequest.class))).thenReturn(HeadBucketResponse.builder().build());

    var headResponse = HeadObjectResponse.builder().build();
    when(s3Client.headObject(any(HeadObjectRequest.class))).thenReturn(headResponse);

    var getResponse = GetObjectResponse.builder()
        .contentType("text/plain")
        .metadata(Collections.emptyMap())
        .contentLength((long) content.length())
        .build();

    var inputStream = new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8));
    var responseInputStream = new ResponseInputStream<>(getResponse, inputStream);

    when(s3Client.getObject(any(GetObjectRequest.class))).thenReturn(responseInputStream);

    var result = cephServiceS3.getAsString(bucketName, contentKey);

    assertThat(result).isPresent().contains(content);
  }

  @Test
  @SneakyThrows
  void readObject() {
    var bucketName = "bucket";
    var contentKey = "key";
    var content = "test content".getBytes();
    var userMetadata = Map.of("name", "value");

    when(s3Client.headBucket(any(HeadBucketRequest.class))).thenReturn(HeadBucketResponse.builder().build());

    var headResponse = HeadObjectResponse.builder()
        .contentType("application/octet-stream")
        .metadata(userMetadata)
        .contentLength((long) content.length)
        .build();
    when(s3Client.headObject(any(HeadObjectRequest.class))).thenReturn(headResponse);

    var getResponse = GetObjectResponse.builder()
        .contentType("application/octet-stream")
        .metadata(userMetadata)
        .contentLength((long) content.length)
        .build();

    var inputStream = new ByteArrayInputStream(content);
    var responseInputStream = new ResponseInputStream<>(getResponse, inputStream);

    when(s3Client.getObject(any(GetObjectRequest.class))).thenReturn(responseInputStream);

    var result = cephServiceS3.get(bucketName, contentKey);

    assertThat(result).isPresent();
    assertThat(result.get().getMetadata().getContentType()).isEqualTo("application/octet-stream");
    assertThat(result.get().getMetadata().getUserMetadata()).isEqualTo(userMetadata);
  }

  @Test
  void readContentWithMetadataDoesNotExist() {
    var bucketName = "bucket";
    var contentKey = "key";

    when(s3Client.headBucket(any(HeadBucketRequest.class))).thenReturn(HeadBucketResponse.builder().build());

    when(s3Client.headObject(any(HeadObjectRequest.class))).thenThrow(NoSuchKeyException.builder().build());

    var result = cephServiceS3.get(bucketName, contentKey);

    assertThat(result).isEmpty();
  }

  @Test
  void putStringContent() {
    var bucketName = "bucket";
    var contentKey = "key";
    var content = "key";

    when(s3Client.headBucket(any(HeadBucketRequest.class))).thenReturn(HeadBucketResponse.builder().build());

    cephServiceS3.put(bucketName, contentKey, content);

    ArgumentCaptor<PutObjectRequest> requestCaptor = ArgumentCaptor.forClass(PutObjectRequest.class);
    ArgumentCaptor<RequestBody> bodyCaptor = ArgumentCaptor.forClass(RequestBody.class);
    verify(s3Client).putObject(requestCaptor.capture(), bodyCaptor.capture());

    var capturedRequest = requestCaptor.getValue();
    assertThat(capturedRequest.bucket()).isEqualTo(bucketName);
    assertThat(capturedRequest.key()).isEqualTo(contentKey);
  }

  @Test
  void putByteArrayContent() {
    var bucketName = "bucket";
    var contentKey = "key";
    var content = "content".getBytes(StandardCharsets.UTF_8);
    var contentType = "application/png";
    var contentLength = (long) content.length;
    var userMetadata = Map.of("name", "value");

    when(s3Client.headBucket(any(HeadBucketRequest.class))).thenReturn(HeadBucketResponse.builder().build());

    var headResponse = HeadObjectResponse.builder()
        .contentType(contentType)
        .metadata(userMetadata)
        .contentLength(contentLength)
        .build();
    when(s3Client.headObject(any(HeadObjectRequest.class))).thenReturn(headResponse);

    when(s3Client.putObject(any(PutObjectRequest.class), any(RequestBody.class))).thenAnswer(invocation -> {
      RequestBody body = invocation.getArgument(1);
      body.contentStreamProvider().newStream().readAllBytes();
      return null;
    });
    var result = cephServiceS3.put(bucketName, contentKey, contentType, Map.of("name", "value"), content);

    assertThat(result.getContentType()).isEqualTo(contentType);
    assertThat(result.getContentLength()).isEqualTo(contentLength);
    assertThat(result.getUserMetadata()).containsAllEntriesOf(userMetadata)
        .containsEntry("checksum", "ed7002b439e9ac845f22357d822bac1444730fbdb6016d3ec9432297b9ec9f73");
  }

  @Test
  void putObjectContentWithContentLength() {
    var bucketName = "bucket";
    var contentKey = "key";
    var content = new ByteArrayInputStream("content".getBytes());
    var contentType = "application/png";
    var contentLength = 999L;
    var userMetadata = Map.of("name", "value");

    when(s3Client.headBucket(any(HeadBucketRequest.class))).thenReturn(HeadBucketResponse.builder().build());

    var headResponse = HeadObjectResponse.builder()
        .contentType(contentType)
        .metadata(userMetadata)
        .contentLength(contentLength)
        .build();
    when(s3Client.headObject(any(HeadObjectRequest.class))).thenReturn(headResponse);

    cephServiceS3.put(bucketName, contentKey, contentType, contentLength, userMetadata, content);

    ArgumentCaptor<PutObjectRequest> requestCaptor = ArgumentCaptor.forClass(PutObjectRequest.class);
    verify(s3Client).putObject(requestCaptor.capture(), any(RequestBody.class));

    var capturedRequest = requestCaptor.getValue();
    assertThat(capturedRequest.contentLength()).isEqualTo(contentLength);
    assertThat(capturedRequest.metadata()).isEqualTo(userMetadata);
    assertThat(capturedRequest.contentType()).isEqualTo(contentType);
  }

  @Test
  void deleteContent() {
    var bucketName = "bucket";
    var contentKey = "key";

    when(s3Client.headBucket(any(HeadBucketRequest.class))).thenReturn(HeadBucketResponse.builder().build());

    cephServiceS3.delete(bucketName, Set.of(contentKey));

    ArgumentCaptor<DeleteObjectsRequest> captor = ArgumentCaptor.forClass(DeleteObjectsRequest.class);
    verify(s3Client, times(1)).deleteObjects(captor.capture());

    var deleteRequest = captor.getValue();
    assertThat(deleteRequest.bucket()).isEqualTo(bucketName);
    assertThat(deleteRequest.delete().objects()).hasSize(1);
    assertThat(deleteRequest.delete().objects().get(0).key()).isEqualTo(contentKey);
  }

  @Test
  void deleteContentWithCommunicationIssues() {
    var bucketName = "bucket";
    var contentKey = "key";

    when(s3Client.headBucket(any(HeadBucketRequest.class))).thenReturn(HeadBucketResponse.builder().build());
    doThrow(new RuntimeException()).when(s3Client).deleteObjects(any(DeleteObjectsRequest.class));

    assertThrows(CephCommunicationException.class,
        () -> cephServiceS3.delete(bucketName, Set.of(contentKey)));
  }

  @Test
  void readContentDoesNotExist() {
    var bucketName = "bucket";
    var contentKey = "key";

    when(s3Client.headBucket(any(HeadBucketRequest.class))).thenReturn(HeadBucketResponse.builder().build());
    when(s3Client.headObject(any(HeadObjectRequest.class))).thenThrow(NoSuchKeyException.builder().build());

    assertThat(cephServiceS3.getAsString(bucketName, contentKey)).isEmpty();
  }

  @Test
  void doesObjectExist() {
    var bucketName = "bucket";
    var contentKey = "key";

    when(s3Client.headBucket(any(HeadBucketRequest.class))).thenReturn(HeadBucketResponse.builder().build());

    var headResponse = HeadObjectResponse.builder().build();
    when(s3Client.headObject(any(HeadObjectRequest.class))).thenReturn(headResponse);

    assertThat(cephServiceS3.exist(bucketName, contentKey)).isTrue();
  }

  @Test
  void testGetKeys() {
    var prefix = "test/files";
    var bucketName = "bucket";
    var objectKey = "test/files/filename.png";

    when(s3Client.headBucket(any(HeadBucketRequest.class))).thenReturn(HeadBucketResponse.builder().build());

    var s3Object = S3Object.builder().key(objectKey).build();
    var v2Response = ListObjectsV2Response.builder()
        .contents(Collections.singletonList(s3Object))
        .build();
    when(s3Client.listObjectsV2(any(ListObjectsV2Request.class))).thenReturn(v2Response);

    var keys = cephServiceS3.getKeys(bucketName, prefix);

    assertThat(keys).hasSize(1);
    assertThat(keys).contains(objectKey);
  }

  @Test
  void testExistKeys() {
    var bucketName = "bucket";
    var contentKey = "key";
    var notExistKey = "notExist";

    lenient().when(s3Client.headBucket(any(HeadBucketRequest.class)))
        .thenReturn(HeadBucketResponse.builder().build());

    when(s3Client.headObject(any(HeadObjectRequest.class))).thenAnswer(invocation -> {
      var request = invocation.getArgument(0, HeadObjectRequest.class);
      if (request.key().equals(notExistKey)) {
        throw NoSuchKeyException.builder().build();
      }
      return HeadObjectResponse.builder().build();
    });

    assertThat(cephServiceS3.exist(bucketName, Set.of(contentKey, notExistKey))).isFalse();
  }

  @Test
  void testGetMetadata() {
    var contentKey = "key";
    var bucketName = "bucket";
    var userMetadata = Map.of(
        "id", contentKey,
        "checksum", "sha256hex",
        "filename", "filename.png"
    );

    when(s3Client.headBucket(any(HeadBucketRequest.class))).thenReturn(HeadBucketResponse.builder().build());

    var headResponse = HeadObjectResponse.builder()
        .contentLength(111L)
        .contentType("image/png")
        .metadata(userMetadata)
        .build();
    when(s3Client.headObject(any(HeadObjectRequest.class))).thenReturn(headResponse);

    var metadata = cephServiceS3.getMetadata(bucketName, Set.of(contentKey));
    assertThat(metadata).hasSize(1);

    var objectMetadata = metadata.get(0);
    assertThat(objectMetadata.getContentLength()).isEqualTo(111L);
    assertThat(objectMetadata.getContentType()).isEqualTo("image/png");
    assertThat(objectMetadata.getUserMetadata().get("id")).isEqualTo(contentKey);
    assertThat(objectMetadata.getUserMetadata().get("checksum")).isEqualTo("sha256hex");
    assertThat(objectMetadata.getUserMetadata().get("filename")).isEqualTo("filename.png");
  }

  @Test
  void testGetMetadataByPrefix() {
    var contentKey = "key";
    var bucketName = "bucket";
    var userMetadata = Map.of(
        "fieldName", "documents",
        "formKey", "document_upload_form"
    );

    when(s3Client.headBucket(any(HeadBucketRequest.class))).thenReturn(HeadBucketResponse.builder().build());

    var s3Object = S3Object.builder().key(contentKey).build();
    var v2Response = ListObjectsV2Response.builder()
        .contents(Collections.singletonList(s3Object))
        .build();
    when(s3Client.listObjectsV2(any(ListObjectsV2Request.class))).thenReturn(v2Response);

    var headResponse = HeadObjectResponse.builder()
        .contentLength(100L)
        .metadata(userMetadata)
        .build();
    when(s3Client.headObject(any(HeadObjectRequest.class))).thenReturn(headResponse);

    var metadata = cephServiceS3.getMetadata(bucketName, contentKey);
    assertThat(metadata).hasSize(1);

    var objectMetadata = metadata.get(0);
    assertThat(objectMetadata.getUserMetadata().get("fieldName")).isEqualTo("documents");
    assertThat(objectMetadata.getUserMetadata().get("formKey")).isEqualTo("document_upload_form");
  }

  @Test
  void testGetKeysInBucket() {
    var bucketName = "bucket";
    var objectKey = "process/1d7fb67b-0125-11ed-8911-0a580a803423/task/Activity_1";

    when(s3Client.headBucket(any(HeadBucketRequest.class))).thenReturn(HeadBucketResponse.builder().build());

    var s3Object = S3Object.builder().key(objectKey).build();
    var v2Response = ListObjectsV2Response.builder()
        .contents(Collections.singletonList(s3Object))
        .build();
    when(s3Client.listObjectsV2(any(ListObjectsV2Request.class))).thenReturn(v2Response);

    var keys = cephServiceS3.getKeys(bucketName);

    assertThat(keys).hasSize(1);
    assertThat(keys).contains(objectKey);
  }

  @Test
  void shouldSetUserMetadataToNewObjectMetadata() {
    var contentKey = "key";
    var bucketName = "bucket";
    var newUserMetadata = Map.of(
        "id", contentKey,
        "checksum", "sha256hex",
        "filename", "filename.png"
    );

    when(s3Client.headBucket(any(HeadBucketRequest.class))).thenReturn(HeadBucketResponse.builder().build());

    var headResponse = HeadObjectResponse.builder()
        .contentLength(100L)
        .metadata(newUserMetadata)
        .build();
    when(s3Client.headObject(any(HeadObjectRequest.class))).thenReturn(headResponse);

    cephServiceS3.setUserMetadata(bucketName, contentKey, newUserMetadata);

    var requestCaptor = ArgumentCaptor.forClass(CopyObjectRequest.class);
    verify(s3Client).copyObject(requestCaptor.capture());

    var copyRequest = requestCaptor.getValue();
    assertThat(copyRequest.metadata().get("id")).isEqualTo(contentKey);
    assertThat(copyRequest.metadata().get("checksum")).isEqualTo("sha256hex");
    assertThat(copyRequest.metadata().get("filename")).isEqualTo("filename.png");
  }

  @Test
  void getAsString_ioExceptionWhileReadingStream_throwsCephCommunicationException() {
    var bucketName = "bucket";
    var contentKey = "key";

    when(s3Client.headBucket(any(HeadBucketRequest.class))).thenReturn(HeadBucketResponse.builder().build());

    when(s3Client.headObject(any(HeadObjectRequest.class))).thenReturn(HeadObjectResponse.builder().build());

    var getResponse = GetObjectResponse.builder().build();
    var throwingStream = new InputStream() {
      @Override
      public int read() throws IOException {
        throw new IOException("stream error");
      }
    };
    when(s3Client.getObject(any(GetObjectRequest.class)))
        .thenReturn(new ResponseInputStream<>(getResponse, throwingStream));

    assertThrows(CephCommunicationException.class,
        () -> cephServiceS3.getAsString(bucketName, contentKey));
  }


  @Test
  void putObjectContentWithNativeChecksum_checksumMergedToUserMetadata() {
    var bucketName = "bucket";
    var contentKey = "key";
    var contentType = "application/octet-stream";
    var contentLength = 7L;

    when(s3Client.headBucket(any(HeadBucketRequest.class))).thenReturn(HeadBucketResponse.builder().build());

    var sha256Base64 = Base64.getEncoder().encodeToString(new byte[32]);
    var headResponse = HeadObjectResponse.builder()
        .contentType(contentType)
        .metadata(Map.of("filename", "test.bin"))
        .contentLength(contentLength)
        .checksumSHA256(sha256Base64)
        .build();
    when(s3Client.headObject(any(HeadObjectRequest.class))).thenReturn(headResponse);

    var result = cephServiceS3.put(bucketName, contentKey, contentType, contentLength,
        Map.of("filename", "test.bin"), new ByteArrayInputStream("content".getBytes()));

    assertThat(result.getUserMetadata()).containsKey("checksum");
    assertThat(result.getUserMetadata().get("checksum"))
        .isEqualTo("0000000000000000000000000000000000000000000000000000000000000000");
    assertThat(result.getUserMetadata().get("filename")).isEqualTo("test.bin");
  }

  @Test
  void shouldSearchFileMetadataWhenOneOfKeysDoesNotExist() {
    var key1 = "key1";
    var key2 = "key2";
    var bucketName = "bucket";
    var userMetadata = Map.of(
        "id", key1,
        "checksum", "sha256hex",
        "filename", "filename.png"
    );

    when(s3Client.headBucket(any(HeadBucketRequest.class))).thenReturn(HeadBucketResponse.builder().build());

    when(s3Client.headObject(any(HeadObjectRequest.class))).thenAnswer(invocation -> {
      var request = invocation.getArgument(0, HeadObjectRequest.class);
      if (request.key().equals(key2)) {
        throw NoSuchKeyException.builder().build();
      }
      return HeadObjectResponse.builder()
          .contentLength(111L)
          .contentType("image/png")
          .metadata(userMetadata)
          .build();
    });

    var metadata = cephServiceS3.getMetadata(bucketName, Set.of(key1, key2));
    assertThat(metadata).hasSize(1);

    var objectMetadata = metadata.get(0);
    assertThat(objectMetadata.getContentLength()).isEqualTo(111L);
    assertThat(objectMetadata.getContentType()).isEqualTo("image/png");
    assertThat(objectMetadata.getUserMetadata().get("id")).contains(key1);
    assertThat(objectMetadata.getUserMetadata().get("checksum")).contains("sha256hex");
    assertThat(objectMetadata.getUserMetadata().get("filename")).contains("filename.png");
  }

  @ParameterizedTest
  @CsvSource({"stream,false,false", "bytes,false,false",
      "stream,true,false", "bytes,true,false",
      "stream,false,true", "bytes,false,true"})
  void putCalculatesFallbackWithoutPersistingIt(String overload, boolean empty, boolean blankChecksum) throws Exception {
    byte[] bytes = empty ? new byte[0] : "streamed content".getBytes(StandardCharsets.UTF_8);
    var metadata = blankChecksum ? Map.of("filename", "file.bin", "checksum", " ")
        : Map.of("filename", "file.bin");
    when(s3Client.headBucket(any(HeadBucketRequest.class))).thenReturn(HeadBucketResponse.builder().build());
    when(s3Client.headObject(any(HeadObjectRequest.class))).thenReturn(HeadObjectResponse.builder()
        .metadata(metadata).contentLength((long) bytes.length).build());
    when(s3Client.putObject(any(PutObjectRequest.class), any(RequestBody.class))).thenAnswer(invocation -> {
      PutObjectRequest request = invocation.getArgument(0);
      RequestBody body = invocation.getArgument(1);
      assertThat(request.metadata()).isEqualTo(metadata);
      assertThat(request.contentLength()).isEqualTo(bytes.length);
      assertThat(request.checksumAlgorithmAsString()).isEqualTo("SHA256");
      var firstAttempt = body.contentStreamProvider().newStream();
      firstAttempt.readNBytes(Math.min(3, bytes.length));
      var retry = body.contentStreamProvider().newStream();
      assertThat(retry.readAllBytes()).isEqualTo(bytes);
      return null;
    });
    var input = new ByteArrayInputStream(bytes) {
      @Override
      public byte[] readAllBytes() {
        if (overload.equals("stream")) {
          throw new AssertionError("Length-aware uploads must remain streaming");
        }
        return super.readAllBytes();
      }
    };
    var result = switch (overload) {
      case "stream" -> cephServiceS3.put("bucket", "key", "application/octet-stream", bytes.length, metadata, input);
      case "bytes" -> cephServiceS3.put("bucket", "key", "application/octet-stream", metadata, bytes);
      default -> throw new IllegalArgumentException("Unknown overload: " + overload);
    };
    assertThat(result.getUserMetadata()).containsEntry("filename", "file.bin")
        .containsEntry("checksum", HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)));
    assertThat(metadata.get("checksum")).isEqualTo(blankChecksum ? " " : null);
    verify(s3Client, never()).copyObject(any(CopyObjectRequest.class));
  }

  @ParameterizedTest
  @CsvSource({"true,true", "true,false", "false,true", "false,false"})
  void putPrefersReturnedChecksums(boolean withLength, boolean nativeChecksum) throws Exception {
    var bytes = "content".getBytes(StandardCharsets.UTF_8);
    when(s3Client.headBucket(any(HeadBucketRequest.class))).thenReturn(HeadBucketResponse.builder().build());
    when(s3Client.headObject(any(HeadObjectRequest.class))).thenReturn(HeadObjectResponse.builder()
        .metadata(Map.of("checksum", "stored-checksum")).contentLength((long) bytes.length)
        .checksumSHA256(nativeChecksum ? Base64.getEncoder().encodeToString(new byte[32]) : null).build());
    when(s3Client.putObject(any(PutObjectRequest.class), any(RequestBody.class))).thenAnswer(invocation -> {
      RequestBody body = invocation.getArgument(1);
      assertThat(body.contentStreamProvider().newStream().readAllBytes()).isEqualTo(bytes);
      return null;
    });
    var result = withLength
        ? cephServiceS3.put("bucket", "key", "text/plain", bytes.length, Map.of(), new ByteArrayInputStream(bytes))
        : cephServiceS3.put("bucket", "key", "text/plain", Map.of(), bytes);
    assertThat(result.getUserMetadata().get("checksum"))
        .isEqualTo(nativeChecksum ? "0".repeat(64) : "stored-checksum");
  }

  @ParameterizedTest
  @CsvSource({"true", "false"})
  void putPropagatesFailureWithoutReadingMetadata(boolean withLength) {
    when(s3Client.headBucket(any(HeadBucketRequest.class))).thenReturn(HeadBucketResponse.builder().build());
    when(s3Client.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
        .thenThrow(new IllegalStateException("upload failed"));
    var input = new ByteArrayInputStream(new byte[] {1});
    assertThrows(CephCommunicationException.class, () -> {
      if (withLength) {
        cephServiceS3.put("bucket", "key", "text/plain", 1, Map.of(), input);
      } else {
        cephServiceS3.put("bucket", "key", "text/plain", Map.of(), new byte[] {1});
      }
    });
    verify(s3Client, never()).headObject(any(HeadObjectRequest.class));
  }

  @ParameterizedTest
  @CsvSource({"stream,missing", "bytes,missing",
      "stream,native", "bytes,native",
      "stream,stored", "bytes,stored"})
  void disabledCalculationBypassesWrapperAndPreservesStorageChecksum(String overload, String checksumSource)
      throws Exception {
    var client = new CephServiceS3Impl(s3Client, false);
    var bytes = "content".getBytes(StandardCharsets.UTF_8);
    var metadata = Map.of("filename", "file.bin");
    when(s3Client.headBucket(any(HeadBucketRequest.class))).thenReturn(HeadBucketResponse.builder().build());
    var head = HeadObjectResponse.builder().contentLength((long) bytes.length).metadata(metadata);
    if (checksumSource.equals("native")) {
      head.checksumSHA256(Base64.getEncoder().encodeToString(new byte[32]));
    } else if (checksumSource.equals("stored")) {
      head.metadata(Map.of("filename", "file.bin", "checksum", "stored-checksum"));
    }
    when(s3Client.headObject(any(HeadObjectRequest.class))).thenAnswer(invocation -> {
      HeadObjectRequest request = invocation.getArgument(0);
      assertThat(request.checksumModeAsString()).isEqualTo("ENABLED");
      return head.build();
    });
    when(s3Client.putObject(any(PutObjectRequest.class), any(RequestBody.class))).thenAnswer(invocation -> {
      PutObjectRequest request = invocation.getArgument(0);
      RequestBody body = invocation.getArgument(1);
      assertThat(request.checksumAlgorithmAsString()).isEqualTo("SHA256");
      assertThat(body.contentStreamProvider().newStream().readAllBytes()).isEqualTo(bytes);
      return null;
    });
    try (var wrappers = mockConstruction(Sha256DigestCalculatingInputStream.class)) {
      var result = switch (overload) {
        case "stream" -> client.put("bucket", "key", "text/plain", bytes.length,
            metadata, new ByteArrayInputStream(bytes));
        case "bytes" -> client.put("bucket", "key", "text/plain", metadata, bytes);
        default -> throw new IllegalArgumentException("Unknown overload: " + overload);
      };
      assertThat(wrappers.constructed()).isEmpty();
      assertThat(result.getUserMetadata()).containsEntry("filename", "file.bin");
      var expected = switch (checksumSource) {
        case "native" -> "0".repeat(64);
        case "stored" -> "stored-checksum";
        default -> null;
      };
      assertThat(result.getUserMetadata().get("checksum")).isEqualTo(expected);
    }
  }
}
