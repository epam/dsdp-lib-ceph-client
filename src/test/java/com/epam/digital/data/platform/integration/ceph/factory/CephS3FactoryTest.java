/*
 * Copyright 2026 EPAM Systems.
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

package com.epam.digital.data.platform.integration.ceph.factory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import com.epam.digital.data.platform.integration.ceph.config.S3ConfigProperties;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3ClientBuilder;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.HeadBucketResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

@ExtendWith(MockitoExtension.class)
class CephS3FactoryTest {

  @ParameterizedTest
  @ValueSource(strings = {"omitted", "true", "false"})
  void boundConfigurationControlsFactoryCreatedUploads(String configuredValue) throws Exception {
    var properties = new S3ConfigProperties();
    var source = new MapConfigurationPropertySource();
    source.put("s3.config.options.path-style-access", "true");
    if (!configuredValue.equals("omitted")) {
      source.put("s3.config.options.calculate-checksum", configuredValue);
    }
    new Binder(source).bind("s3.config", Bindable.ofInstance(properties));
    boolean enabled = !configuredValue.equals("false");
    assertThat(properties.getOptions().isCalculateChecksum()).isEqualTo(enabled);

    var sdk = mock(S3Client.class);
    var builder = mock(S3ClientBuilder.class, RETURNS_SELF);
    when(builder.build()).thenReturn(sdk);
    when(sdk.headBucket(any(HeadBucketRequest.class))).thenReturn(HeadBucketResponse.builder().build());
    var bytes = "factory upload".getBytes(StandardCharsets.UTF_8);
    when(sdk.headObject(any(HeadObjectRequest.class))).thenReturn(HeadObjectResponse.builder()
        .contentLength((long) bytes.length).build());
    when(sdk.putObject(any(PutObjectRequest.class), any(RequestBody.class))).thenAnswer(invocation -> {
      RequestBody body = invocation.getArgument(1);
      assertThat(body.contentStreamProvider().newStream().readAllBytes()).isEqualTo(bytes);
      return null;
    });
    try (var clientFactory = mockStatic(S3Client.class)) {
      clientFactory.when(S3Client::builder).thenReturn(builder);
      var client = new CephS3Factory(properties, null)
          .createCephService("http://localhost:9000", "test-key", "test-secret");
      var result = client.put("bucket", "key", "text/plain", Map.of(), bytes);
      var expected = enabled ? HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)) : null;
      assertThat(result.getUserMetadata().get("checksum")).isEqualTo(expected);
    }
  }
}
