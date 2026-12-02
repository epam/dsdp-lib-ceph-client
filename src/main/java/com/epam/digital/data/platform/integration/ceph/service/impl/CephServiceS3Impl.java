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

package com.epam.digital.data.platform.integration.ceph.service.impl;

import com.epam.digital.data.platform.integration.ceph.exception.CephCommunicationException;
import com.epam.digital.data.platform.integration.ceph.exception.MisconfigurationException;
import com.epam.digital.data.platform.integration.ceph.model.CephObject;
import com.epam.digital.data.platform.integration.ceph.model.CephObjectMetadata;
import com.epam.digital.data.platform.integration.ceph.service.CephService;
import com.epam.digital.data.platform.integration.ceph.wrapper.Sha256DigestCalculatingInputStream;
import lombok.extern.slf4j.Slf4j;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.ChecksumAlgorithm;
import software.amazon.awssdk.services.s3.model.ChecksumMode;
import software.amazon.awssdk.services.s3.model.CopyObjectRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectsRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.NoSuchBucketException;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.ObjectIdentifier;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.model.S3Object;

import java.io.IOException;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;

@Slf4j
public class CephServiceS3Impl implements CephService {

  private static final int CHUNK_SIZE = 100;
  private static final String CHECKSUM_METADATA_KEY = "checksum";
  private static final HexFormat HEX_FORMAT = HexFormat.of();
  private final S3Client cephS3Client;
  private final boolean calculateChecksum;

  /**
   * Creates a client with configurable local checksum calculation.
   * @param cephS3Client underlying S3 client
   * @param calculateChecksum whether to calculate a local SHA-256 fallback during uploads
   */
  public CephServiceS3Impl(S3Client cephS3Client, boolean calculateChecksum) {
    this.cephS3Client = cephS3Client;
    this.calculateChecksum = calculateChecksum;
  }

  @Override
  public Optional<CephObject> get(String cephBucketName, String key) {
    log.info("Getting file with key {} from ceph bucket {}", key, cephBucketName);
    assertBucketExists(cephBucketName);
    var doesContentExist = execute(() -> objectExists(cephBucketName, key));
    if (Boolean.FALSE.equals(doesContentExist)) {
      log.info("File {} wasn't found in ceph bucket {}", key, cephBucketName);
      return Optional.empty();
    }
    var result = execute(() -> Optional.of(getObject(cephBucketName, key)));
    log.info("File {} was found in ceph bucket {}", key, cephBucketName);
    return result.map(this::toCephObject);
  }

  @Override
  public Optional<String> getAsString(String cephBucketName, String key) {
    log.info("Getting content with key {} from ceph bucket {}", key, cephBucketName);
    assertBucketExists(cephBucketName);
    var doesContentExist = execute(() -> objectExists(cephBucketName, key));
    if (Boolean.FALSE.equals(doesContentExist)) {
      log.warn("Content {} wasn't found in ceph bucket {}", key, cephBucketName);
      return Optional.empty();
    }
    var result = execute(() -> Optional.of(getObjectAsString(cephBucketName, key)));
    log.info("Content {} was found in ceph bucket {}", key, cephBucketName);
    return result;
  }

  @Override
  public void put(String cephBucketName, String key, String content) {
    log.info("Putting content with key {} to ceph bucket {}", key, cephBucketName);
    assertBucketExists(cephBucketName);
    executeRunnable(() -> {
      var putRequest = PutObjectRequest.builder()
          .bucket(cephBucketName)
          .key(key)
          .build();
      cephS3Client.putObject(putRequest, RequestBody.fromString(content));
    });
    log.info("Content {} was put to ceph bucket {}", key, cephBucketName);
  }

  /** {@inheritDoc} */
  @Override
  public CephObjectMetadata put(String cephBucketName, String key, String contentType,
                                Map<String, String> userMetadata, byte[] bytes) {
    return put(cephBucketName, key, contentType, bytes.length, userMetadata, new ByteArrayInputStream(bytes));
  }

  @Override
  public CephObjectMetadata put(String cephBucketName, String key, String contentType,
                                long contentLength, Map<String, String> userMetadata, InputStream content) {
    log.info("Putting file with key {} to ceph bucket {}", key, cephBucketName);
    assertBucketExists(cephBucketName);
    var result = execute(() -> {
      var putRequest = PutObjectRequest.builder()
          .bucket(cephBucketName)
          .key(key)
          .contentType(contentType)
          .contentLength(contentLength)
          .checksumAlgorithm(ChecksumAlgorithm.SHA256)
          .metadata(userMetadata)
          .build();
      if (!calculateChecksum) {
        cephS3Client.putObject(putRequest, RequestBody.fromInputStream(content, contentLength));
        return toCephObjectMetadata(getObjectMetadata(cephBucketName, key));
      }
      var digestStream = new Sha256DigestCalculatingInputStream(content);
      cephS3Client.putObject(putRequest, RequestBody.fromInputStream(digestStream, contentLength));
      return toCephObjectMetadata(getObjectMetadata(cephBucketName, key),
          HEX_FORMAT.formatHex(digestStream.getDigest()));
    });
    log.info("File {} was put to ceph bucket {}", key, cephBucketName);
    return result;
  }

  @Override
  public void delete(String cephBucketName, Set<String> keys) {
    log.info("Deleting files with keys {} from ceph bucket {}", keys, cephBucketName);
    assertBucketExists(cephBucketName);
    executeRunnable(() -> {
      var keyList = new ArrayList<>(keys);
      var totalKeys = keyList.size();
      for (int i = 0; i < totalKeys; i += CHUNK_SIZE) {
        var chunk = keyList.subList(i, Math.min(totalKeys, i + CHUNK_SIZE));
        var objectIdentifiers = chunk.stream()
            .map(key -> ObjectIdentifier.builder().key(key).build())
            .toList();
        var deleteRequest = DeleteObjectsRequest.builder()
            .bucket(cephBucketName)
            .delete(delete -> delete.objects(objectIdentifiers))
            .build();
        cephS3Client.deleteObjects(deleteRequest);
      }
    });
    log.info("Files {} was deleted from ceph bucket {}", keys, cephBucketName);
  }

  @Override
  public Boolean exist(String cephBucketName, Set<String> keys) {
    log.info("Checking if all files with keys {} exist in ceph bucket {}", keys, cephBucketName);
    assertBucketExists(cephBucketName);
    var result = execute(
        () -> keys.stream().allMatch(k -> objectExists(cephBucketName, k)));
    log.info("All files {} existing in ceph bucket {} - {}", keys, cephBucketName, result);
    return result;
  }

  @Override
  public Boolean exist(String cephBucketName, String key) {
    log.info("Checking if object with key {} exists in ceph bucket {}", key, cephBucketName);
    assertBucketExists(cephBucketName);
    var result = execute(() -> objectExists(cephBucketName, key));
    log.info("Object {} existing in ceph bucket {} - {}", key, cephBucketName, result);
    return result;
  }

  @Override
  public Set<String> getKeys(String cephBucketName, String prefix) {
    log.info("Getting all ceph keys with prefix {} from ceph bucket {}", prefix, cephBucketName);
    assertBucketExists(cephBucketName);

    var keys = new HashSet<String>();
    String continuationToken = null;
    do {
      var request = ListObjectsV2Request.builder()
          .bucket(cephBucketName)
          .prefix(prefix)
          .continuationToken(continuationToken)
          .build();
      var result = cephS3Client.listObjectsV2(request);

      result.contents().stream()
          .map(S3Object::key)
          .forEach(keys::add);

      continuationToken = result.nextContinuationToken();
    } while (continuationToken != null);

    log.info("Found {} keys for prefix {} in ceph bucket {}", keys.size(), prefix, cephBucketName);
    return keys;
  }

  @Override
  public Set<String> getKeys(String cephBucketName) {
    log.info("Getting all ceph keys from bucket {}", cephBucketName);
    assertBucketExists(cephBucketName);
    var result = execute(() -> {
      var request = ListObjectsV2Request.builder()
          .bucket(cephBucketName)
          .build();
      return cephS3Client.listObjectsV2(request).contents().stream()
          .map(S3Object::key).collect(Collectors.toSet());
    });
    log.info("Found {} keys from bucket {}", result.size(), cephBucketName);
    return result;
  }

  @Override
  public List<CephObjectMetadata> getMetadata(String cephBucketName, Set<String> keys) {
    log.info("Getting file metadata for keys {} from ceph bucket {}", keys, cephBucketName);
    assertBucketExists(cephBucketName);
    var existingKeys = execute(
        () -> keys.stream().filter(k -> objectExists(cephBucketName, k)).toList());
    if (existingKeys.isEmpty()) {
      log.info("Files {} wasn't found in ceph bucket {}", keys, cephBucketName);
      return Collections.emptyList();
    }
    var result = execute(() -> existingKeys.stream()
        .map(k -> getObjectMetadata(cephBucketName, k)).toList());

    log.info("Files metadata {} was found in ceph bucket {}", existingKeys, cephBucketName);
    return toCephObjectMetadataList(result);
  }

  @Override
  public List<CephObjectMetadata> getMetadata(String cephBucketName, String keyPrefix) {
    log.info("Getting file metadata by key prefix {} from ceph bucket {}", keyPrefix,
        cephBucketName);
    assertBucketExists(cephBucketName);
    var keys = execute(() -> {
      var request = ListObjectsV2Request.builder()
          .bucket(cephBucketName)
          .prefix(keyPrefix)
          .build();
      return cephS3Client.listObjectsV2(request).contents().stream()
          .map(S3Object::key).collect(Collectors.toSet());
    });
    var result = execute(() -> keys.stream()
        .map(k -> getObjectMetadata(cephBucketName, k)).toList());
    log.info("Files metadata {} was found in ceph bucket {}", keys, cephBucketName);
    return toCephObjectMetadataList(result);
  }

  @Override
  public CephObjectMetadata setUserMetadata(String cephBucketName, String key,
                                            Map<String, String> userMetadata) {
    assertBucketExists(cephBucketName);

    var request = CopyObjectRequest.builder()
        .sourceBucket(cephBucketName)
        .sourceKey(key)
        .destinationBucket(cephBucketName)
        .destinationKey(key)
        .metadata(userMetadata)
        .metadataDirective("REPLACE")
        .build();

    var result = execute(() -> {
      cephS3Client.copyObject(request);
      return getObjectMetadata(cephBucketName, key);
    });
    log.info("User metadata has been assigned to the object with the key {} in the bucket {}",
        key, cephBucketName);
    return toCephObjectMetadata(result);
  }

  private void assertBucketExists(String cephBucketName) {
    log.debug("Checking if bucket {} exists", cephBucketName);
    try {
      execute(() -> cephS3Client.headBucket(
          HeadBucketRequest.builder().bucket(cephBucketName).build()));
    } catch (CephCommunicationException e) {
      var cause = e.getCause();
      if (cause instanceof S3Exception s3e && s3e.statusCode() == 404) {
        throw new MisconfigurationException(
            String.format("Bucket %s hasn't found", cephBucketName));
      }
      if (cause instanceof S3Exception s3e && s3e.statusCode() == 403) {
        throw new MisconfigurationException(
            String.format("Bucket %s is not accessible", cephBucketName));
      }
      throw e;
    }
  }

  private <T> T execute(Supplier<T> supplier) {
    try {
      return supplier.get();
    } catch (RuntimeException exception) {
      throw new CephCommunicationException(exception.getMessage(), exception);
    }
  }

  private void executeRunnable(Runnable runnable) {
    try {
      runnable.run();
    } catch (RuntimeException exception) {
      throw new CephCommunicationException(exception.getMessage(), exception);
    }
  }

  private boolean objectExists(String bucketName, String key) {
    try {
      var request = HeadObjectRequest.builder()
          .bucket(bucketName)
          .key(key)
          .build();
      cephS3Client.headObject(request);
      return true;
    } catch (NoSuchKeyException e) {
      log.debug("Object with key {} doesn't exist in bucket {}. {}", key, bucketName, e.getMessage());
      return false;
    }
  }

  private ResponseInputStream<GetObjectResponse> getObject(String bucketName, String key) {
    var request = GetObjectRequest.builder()
        .bucket(bucketName)
        .key(key)
        .build();
    return cephS3Client.getObject(request);
  }

  private String getObjectAsString(String bucketName, String key) {
    var request = GetObjectRequest.builder()
        .bucket(bucketName)
        .key(key)
        .build();
    try (ResponseInputStream<GetObjectResponse> response = cephS3Client.getObject(request)) {
      return new String(response.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new CephCommunicationException("Failed to read object as string", e);
    }
  }

  private HeadObjectResponse getObjectMetadata(String bucketName, String key) {
    var request = HeadObjectRequest.builder()
        .bucket(bucketName)
        .key(key)
        .checksumMode(ChecksumMode.ENABLED)
        .build();
    return cephS3Client.headObject(request);
  }

  private List<CephObjectMetadata> toCephObjectMetadataList(
      List<HeadObjectResponse> objectMetadataList) {
    return objectMetadataList.stream().map(this::toCephObjectMetadata).toList();
  }

  private CephObjectMetadata toCephObjectMetadata(HeadObjectResponse objectMetadata) {
    return toCephObjectMetadata(objectMetadata, null);
  }

  private CephObjectMetadata toCephObjectMetadata(HeadObjectResponse objectMetadata, String calculatedChecksum) {
    Map<String, String> userMetadata = objectMetadata.metadata();
    String nativeChecksumBase64 = objectMetadata.checksumSHA256();
    if (nativeChecksumBase64 != null && !nativeChecksumBase64.isEmpty()) {
      userMetadata = new HashMap<>(userMetadata);
      byte[] checksumBytes = Base64.getDecoder().decode(nativeChecksumBase64);
      userMetadata.put(CHECKSUM_METADATA_KEY, HEX_FORMAT.formatHex(checksumBytes));
    } else if (calculatedChecksum != null
        && (userMetadata.get(CHECKSUM_METADATA_KEY) == null
            || userMetadata.get(CHECKSUM_METADATA_KEY).isBlank())) {
      userMetadata = new HashMap<>(userMetadata);
      userMetadata.put(CHECKSUM_METADATA_KEY, calculatedChecksum);
    }

    return CephObjectMetadata.builder()
        .contentType(objectMetadata.contentType())
        .userMetadata(userMetadata)
        .contentLength(objectMetadata.contentLength())
        .build();
  }


  private CephObject toCephObject(ResponseInputStream<GetObjectResponse> response) {
    var sdkResponse = response.response();
    var metadata = CephObjectMetadata.builder()
        .contentType(sdkResponse.contentType())
        .userMetadata(sdkResponse.metadata())
        .contentLength(sdkResponse.contentLength())
        .build();
    return CephObject.builder()
        .metadata(metadata)
        .content(response)
        .build();
  }
}
