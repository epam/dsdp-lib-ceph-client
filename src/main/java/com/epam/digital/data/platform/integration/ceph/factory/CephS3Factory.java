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

package com.epam.digital.data.platform.integration.ceph.factory;

import com.epam.digital.data.platform.integration.ceph.config.S3ConfigProperties;
import com.epam.digital.data.platform.integration.ceph.model.Protocol;
import com.epam.digital.data.platform.integration.ceph.service.CephService;
import com.epam.digital.data.platform.integration.ceph.service.impl.CephServiceS3Impl;
import java.net.URI;
import lombok.extern.slf4j.Slf4j;
import org.apache.http.conn.ssl.NoopHostnameVerifier;
import org.apache.http.conn.ssl.SSLConnectionSocketFactory;
import org.springframework.boot.ssl.SslBundles;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.http.apache.ApacheHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;

@Slf4j
public class CephS3Factory {

  private static final String AWS_CEPH_BUNDLE = "aws-ceph";

  private final S3ConfigProperties s3ConfigProperties;
  private final SslBundles sslBundles;

  public CephS3Factory(S3ConfigProperties s3ConfigProperties, SslBundles sslBundles) {
    this.s3ConfigProperties = s3ConfigProperties;
    this.sslBundles = sslBundles;
  }

  public CephService createCephService(
      String cephEndpoint, String cephAccessKey, String cephSecretKey) {
    return new CephServiceS3Impl(s3Client(cephEndpoint, cephAccessKey, cephSecretKey));
  }

  private S3Client s3Client(
      String cephEndpoint, String cephAccessKey, String cephSecretKey) {
    var clientProperties = s3ConfigProperties.getClient();
    var optionsProperties = s3ConfigProperties.getOptions();

    var protocol = clientProperties.getProtocol();
    var endpointUri = URI.create(cephEndpoint);

    var s3Configuration = S3Configuration.builder()
        .pathStyleAccessEnabled(optionsProperties.isPathStyleAccess())
        .build();

    var httpClientBuilder = ApacheHttpClient.builder();
    configureHttpClient(httpClientBuilder, protocol);

    return S3Client.builder()
        .endpointOverride(endpointUri)
        .region(Region.of(clientProperties.getRegion()))
        .credentialsProvider(
            StaticCredentialsProvider.create(
                AwsBasicCredentials.create(cephAccessKey, cephSecretKey)))
        .serviceConfiguration(s3Configuration)
        .httpClientBuilder(httpClientBuilder)
        .build();
  }

  private void configureHttpClient(ApacheHttpClient.Builder builder, Protocol protocol) {
    if (protocol == Protocol.HTTP) {
      return;
    }
    configureSslSocketFactory(builder);
  }

  private void configureSslSocketFactory(ApacheHttpClient.Builder builder) {
    var sslBundle = sslBundles.getBundle(AWS_CEPH_BUNDLE);
    if (sslBundle == null) {
      log.info("SSL bundle '{}' not found. Proceeding without SSL socket factory", AWS_CEPH_BUNDLE);
      return;
    }

    var sslContext = sslBundle.createSslContext();
    var socketFactory = new SSLConnectionSocketFactory(
        sslContext,
        NoopHostnameVerifier.INSTANCE
    );
    builder.socketFactory(socketFactory);
    log.info("SSL socket factory configured from {} bundle", AWS_CEPH_BUNDLE);
  }
}

