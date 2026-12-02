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

import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import java.io.IOException;
import org.springframework.boot.ssl.NoSuchSslBundleException;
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
    return new CephServiceS3Impl(s3Client(cephEndpoint, cephAccessKey, cephSecretKey),
        s3ConfigProperties.getOptions().isCalculateChecksum());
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
    try {
      var sslBundle = sslBundles.getBundle(AWS_CEPH_BUNDLE);
      var sslContext = sslBundle.createSslContext();
      // Mirror SdkTlsSocketFactory: disable JSSE endpoint identification so that the
      // NoopHostnameVerifier above (not Java's built-in TLS check) is the sole gatekeeper.
      // Without this, Java 17/21 performs its own hostname check inside startHandshake()
      // and resets the connection when the Ceph cert CN/SAN doesn't match the endpoint.
      var socketFactory = new SSLConnectionSocketFactory(sslContext, NoopHostnameVerifier.INSTANCE) {
        @Override
        protected void prepareSocket(SSLSocket socket) throws IOException {
          super.prepareSocket(socket);
          SSLParameters params = socket.getSSLParameters();
          params.setEndpointIdentificationAlgorithm(null);
          socket.setSSLParameters(params);
        }
      };
      builder.socketFactory(socketFactory);
      log.info("SSL socket factory configured from {} bundle", AWS_CEPH_BUNDLE);
    } catch (NoSuchSslBundleException e) {
      log.info("SSL bundle '{}' not found. Proceeding without SSL socket factory. Caused by: {}",
          AWS_CEPH_BUNDLE, e.getMessage());
    }
  }
}

