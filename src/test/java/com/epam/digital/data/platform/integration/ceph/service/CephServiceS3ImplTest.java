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
import lombok.SneakyThrows;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.Bucket;
import software.amazon.awssdk.services.s3.model.CopyObjectRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectsRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.ListBucketsResponse;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Response;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Object;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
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
    cephServiceS3 = new CephServiceS3Impl(s3Client);
  }

  @Test
  void readContentFromNonExistingBucket() {
    var bucketName = "bucket";
    var contentKey = "key";

    var emptyListResponse = ListBucketsResponse.builder().buckets(Collections.emptyList()).build();
    when(s3Client.listBuckets()).thenReturn(emptyListResponse);

    assertThrows(MisconfigurationException.class,
        () -> cephServiceS3.getAsString(bucketName, contentKey));
  }

  @Test
  void readContentWithCommunicationIssues() {
    var bucketName = "bucket";
    var contentKey = "key";

    when(s3Client.listBuckets()).thenThrow(new RuntimeException());

    assertThrows(CephCommunicationException.class,
        () -> cephServiceS3.getAsString(bucketName, contentKey));
  }

  @Test
  void readContentAsString() {
    var bucketName = "bucket";
    var contentKey = "key";
    var content = "test";

    var bucket = Bucket.builder().name(bucketName).build();
    var listResponse = ListBucketsResponse.builder().buckets(Collections.singletonList(bucket)).build();
    when(s3Client.listBuckets()).thenReturn(listResponse);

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

    var bucket = Bucket.builder().name(bucketName).build();
    var listResponse = ListBucketsResponse.builder().buckets(Collections.singletonList(bucket)).build();
    when(s3Client.listBuckets()).thenReturn(listResponse);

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

    var bucket = Bucket.builder().name(bucketName).build();
    var listResponse = ListBucketsResponse.builder().buckets(Collections.singletonList(bucket)).build();
    when(s3Client.listBuckets()).thenReturn(listResponse);

    when(s3Client.headObject(any(HeadObjectRequest.class))).thenThrow(NoSuchKeyException.builder().build());

    var result = cephServiceS3.get(bucketName, contentKey);

    assertThat(result).isEmpty();
  }

  @Test
  void putStringContent() {
    var bucketName = "bucket";
    var contentKey = "key";
    var content = "key";

    var bucket = Bucket.builder().name(bucketName).build();
    var listResponse = ListBucketsResponse.builder().buckets(Collections.singletonList(bucket)).build();
    when(s3Client.listBuckets()).thenReturn(listResponse);

    cephServiceS3.put(bucketName, contentKey, content);

    ArgumentCaptor<PutObjectRequest> requestCaptor = ArgumentCaptor.forClass(PutObjectRequest.class);
    ArgumentCaptor<RequestBody> bodyCaptor = ArgumentCaptor.forClass(RequestBody.class);
    verify(s3Client).putObject(requestCaptor.capture(), bodyCaptor.capture());

    var capturedRequest = requestCaptor.getValue();
    assertThat(capturedRequest.bucket()).isEqualTo(bucketName);
    assertThat(capturedRequest.key()).isEqualTo(contentKey);
  }

  @Test
  void putObjectContent() throws IOException {
    var bucketName = "bucket";
    var contentKey = "key";
    var content = new ByteArrayInputStream("content".getBytes());
    var contentType = "application/png";
    var contentLength = 1000L;
    var userMetadata = Map.of("name", "value");

    var bucket = Bucket.builder().name(bucketName).build();
    var listResponse = ListBucketsResponse.builder().buckets(Collections.singletonList(bucket)).build();
    when(s3Client.listBuckets()).thenReturn(listResponse);

    var headResponse = HeadObjectResponse.builder()
        .contentType(contentType)
        .metadata(userMetadata)
        .contentLength(contentLength)
        .build();
    when(s3Client.headObject(any(HeadObjectRequest.class))).thenReturn(headResponse);

    var result = cephServiceS3.put(bucketName, contentKey, contentType, Map.of("name", "value"), content);

    assertThat(result.getContentType()).isEqualTo(contentType);
    assertThat(result.getContentLength()).isEqualTo(contentLength);
    assertThat(result.getUserMetadata()).isEqualTo(userMetadata);
  }

  @Test
  void putObjectContentWithContentLength() {
    var bucketName = "bucket";
    var contentKey = "key";
    var content = new ByteArrayInputStream("content".getBytes());
    var contentType = "application/png";
    var contentLength = 999L;
    var userMetadata = Map.of("name", "value");

    var bucket = Bucket.builder().name(bucketName).build();
    var listResponse = ListBucketsResponse.builder().buckets(Collections.singletonList(bucket)).build();
    when(s3Client.listBuckets()).thenReturn(listResponse);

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

    var bucket = Bucket.builder().name(bucketName).build();
    var listResponse = ListBucketsResponse.builder().buckets(Collections.singletonList(bucket)).build();
    when(s3Client.listBuckets()).thenReturn(listResponse);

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

    var bucket = Bucket.builder().name(bucketName).build();
    var listResponse = ListBucketsResponse.builder().buckets(Collections.singletonList(bucket)).build();
    when(s3Client.listBuckets()).thenReturn(listResponse);
    doThrow(new RuntimeException()).when(s3Client).deleteObjects(any(DeleteObjectsRequest.class));

    assertThrows(CephCommunicationException.class,
        () -> cephServiceS3.delete(bucketName, Set.of(contentKey)));
  }

  @Test
  void readContentDoesNotExist() {
    var bucketName = "bucket";
    var contentKey = "key";

    var bucket = Bucket.builder().name(bucketName).build();
    var listResponse = ListBucketsResponse.builder().buckets(Collections.singletonList(bucket)).build();
    when(s3Client.listBuckets()).thenReturn(listResponse);
    when(s3Client.headObject(any(HeadObjectRequest.class))).thenThrow(NoSuchKeyException.builder().build());

    assertThat(cephServiceS3.getAsString(bucketName, contentKey)).isEmpty();
  }

  @Test
  void doesObjectExist() {
    var bucketName = "bucket";
    var contentKey = "key";

    var bucket = Bucket.builder().name(bucketName).build();
    var listResponse = ListBucketsResponse.builder().buckets(Collections.singletonList(bucket)).build();
    when(s3Client.listBuckets()).thenReturn(listResponse);

    var headResponse = HeadObjectResponse.builder().build();
    when(s3Client.headObject(any(HeadObjectRequest.class))).thenReturn(headResponse);

    assertThat(cephServiceS3.exist(bucketName, contentKey)).isTrue();
  }

  @Test
  void testGetKeys() {
    var prefix = "test/files";
    var bucketName = "bucket";
    var objectKey = "test/files/filename.png";

    var bucket = Bucket.builder().name(bucketName).build();
    var listResponse = ListBucketsResponse.builder().buckets(Collections.singletonList(bucket)).build();
    when(s3Client.listBuckets()).thenReturn(listResponse);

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

    var bucket = Bucket.builder().name(bucketName).build();
    var listResponse = ListBucketsResponse.builder().buckets(Collections.singletonList(bucket)).build();
    lenient().when(s3Client.listBuckets()).thenReturn(listResponse);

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

    var bucket = Bucket.builder().name(bucketName).build();
    var listResponse = ListBucketsResponse.builder().buckets(Collections.singletonList(bucket)).build();
    when(s3Client.listBuckets()).thenReturn(listResponse);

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

    var bucket = Bucket.builder().name(bucketName).build();
    var listResponse = ListBucketsResponse.builder().buckets(Collections.singletonList(bucket)).build();
    when(s3Client.listBuckets()).thenReturn(listResponse);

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

    var bucket = Bucket.builder().name(bucketName).build();
    var listResponse = ListBucketsResponse.builder().buckets(Collections.singletonList(bucket)).build();
    when(s3Client.listBuckets()).thenReturn(listResponse);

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

    var bucket = Bucket.builder().name(bucketName).build();
    var listResponse = ListBucketsResponse.builder().buckets(Collections.singletonList(bucket)).build();
    when(s3Client.listBuckets()).thenReturn(listResponse);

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
  void shouldSearchFileMetadataWhenOneOfKeysDoesNotExist() {
    var key1 = "key1";
    var key2 = "key2";
    var bucketName = "bucket";
    var userMetadata = Map.of(
        "id", key1,
        "checksum", "sha256hex",
        "filename", "filename.png"
    );

    var bucket = Bucket.builder().name(bucketName).build();
    var listResponse = ListBucketsResponse.builder().buckets(Collections.singletonList(bucket)).build();
    when(s3Client.listBuckets()).thenReturn(listResponse);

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
}