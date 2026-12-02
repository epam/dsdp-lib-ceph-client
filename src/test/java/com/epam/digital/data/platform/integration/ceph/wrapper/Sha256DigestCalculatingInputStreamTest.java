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

package com.epam.digital.data.platform.integration.ceph.wrapper;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.NoSuchAlgorithmException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.apache.commons.codec.binary.Hex;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class Sha256DigestCalculatingInputStreamTest {

  private static final String INITIAL_CHECKSUM =
      "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";
  private static final String EXPECTED_CHECKSUM =
      "039058c6f2c0cb492c533b0a4d14ef77cc0f78abccced5287d84a1a2011cfb81";
  private Sha256DigestCalculatingInputStream instance;

  @BeforeEach
  void beforeEach() {
    var inputStream = new ByteArrayInputStream(new byte[]{1, 2, 3});
    instance = new Sha256DigestCalculatingInputStream(inputStream);
  }

  @Test
  void shouldCorrectlyCountChecksumWhenReadOneByOneByte() throws IOException {
    String initialChecksum = Hex.encodeHexString(instance.getDigest());
    instance.read();
    instance.read();
    instance.read();
    String finalChecksum = Hex.encodeHexString(instance.getDigest());

    assertThat(initialChecksum).isEqualTo(INITIAL_CHECKSUM);
    assertThat(finalChecksum).isEqualTo(EXPECTED_CHECKSUM);
  }

  @Test
  void shouldResetChecksumToInitialValueIfCallGetDigestMoreThenOnce() throws IOException {
    instance.read();
    instance.read();
    instance.read();

    String finalChecksum = Hex.encodeHexString(instance.getDigest());
    assertThat(finalChecksum).isEqualTo(EXPECTED_CHECKSUM);

    finalChecksum = Hex.encodeHexString(instance.getDigest());
    assertThat(finalChecksum).isEqualTo(INITIAL_CHECKSUM);
  }

  @Test
  void shouldCorrectlyCountChecksumWhenReadUsingByteBuffer() throws IOException {
    String initialChecksum = Hex.encodeHexString(instance.getDigest());
    instance.read();
    instance.read(new byte[1]);
    instance.read(new byte[instance.available()]);
    String finalChecksum = Hex.encodeHexString(instance.getDigest());

    assertThat(initialChecksum).isEqualTo(INITIAL_CHECKSUM);
    assertThat(finalChecksum).isEqualTo(EXPECTED_CHECKSUM);
  }

  @Test
  void shouldCorrectlyCountChecksumWhenUsedMarkAndReset() throws IOException {
    instance.read();
    instance.mark(2);
    instance.read();
    instance.reset();
    instance.read();
    instance.read();

    String finalChecksum = Hex.encodeHexString(instance.getDigest());
    assertThat(finalChecksum).isEqualTo(EXPECTED_CHECKSUM);
  }

  @Test
  void hashesSingleBulkAndSkippedBytesAcrossResets() throws Exception {
    var bytes = "0123456789".getBytes(StandardCharsets.UTF_8);
    var stream = new Sha256DigestCalculatingInputStream(new ByteArrayInputStream(bytes));
    assertThat(stream.skip(-1)).isZero();
    assertThat(stream.read()).isEqualTo('0');
    stream.mark(100);
    assertThat(stream.readNBytes(3)).containsExactly((byte) '1', (byte) '2', (byte) '3');
    stream.reset();
    assertThat(stream.skip(3)).isEqualTo(3);
    assertThat(stream.readNBytes(2)).containsExactly((byte) '4', (byte) '5');
    assertThat(stream.skip(100)).isEqualTo(4);
    assertThat(stream.read()).isEqualTo(-1);
    assertThat(stream.getDigest()).isEqualTo(MessageDigest.getInstance("SHA-256").digest(bytes));
  }

  @Test
  void emptyInputAndEofDoNotChangeDigest() throws IOException {
    var stream = new Sha256DigestCalculatingInputStream(new ByteArrayInputStream(new byte[0]));
    assertThat(stream.read()).isEqualTo(-1);
    assertThat(stream.read(new byte[4], 1, 2)).isEqualTo(-1);
    assertThat(stream.skip(1)).isZero();
    assertThat(Hex.encodeHexString(stream.getDigest())).isEqualTo(INITIAL_CHECKSUM);
  }

  @Test
  void bulkReadHashesOnlyReturnedBytesAtRequestedOffset() throws IOException {
    var buffer = new byte[] {9, 9, 9, 9, 9, 9};
    assertThat(instance.read(buffer, 2, 0)).isZero();
    assertThat(instance.read(buffer, 2, 4)).isEqualTo(3);
    assertThat(buffer).containsExactly(9, 9, 1, 2, 3, 9);
    assertThat(instance.read(buffer, 0, buffer.length)).isEqualTo(-1);
    assertThat(Hex.encodeHexString(instance.getDigest())).isEqualTo(EXPECTED_CHECKSUM);
  }

  @Test
  void skipHashesMultipleBuffersAndStopsAtEof() throws Exception {
    var bytes = new byte[20000];
    for (int i = 0; i < bytes.length; i++) {
      bytes[i] = (byte) i;
    }
    var stream = new Sha256DigestCalculatingInputStream(new ByteArrayInputStream(bytes));
    assertThat(stream.skip(0)).isZero();
    assertThat(stream.skip(-10)).isZero();
    assertThat(stream.skip(Long.MAX_VALUE)).isEqualTo(bytes.length);
    assertThat(stream.getDigest()).isEqualTo(MessageDigest.getInstance("SHA-256").digest(bytes));
  }

  @Test
  void skipMakesProgressWhenBulkReadReturnsZero() throws Exception {
    var input = mock(InputStream.class);
    when(input.read(any(byte[].class), anyInt(), anyInt())).thenReturn(0);
    when(input.read()).thenReturn(1, 2, 3, -1);
    var stream = new Sha256DigestCalculatingInputStream(input);
    assertThat(stream.skip(10)).isEqualTo(3);
    assertThat(Hex.encodeHexString(stream.getDigest())).isEqualTo(EXPECTED_CHECKSUM);
  }

  @Test
  void resetWithoutExplicitMarkRestoresInitialDigest() throws IOException {
    instance.read();
    instance.reset();
    assertThat(instance.readAllBytes()).containsExactly(1, 2, 3);
    assertThat(Hex.encodeHexString(instance.getDigest())).isEqualTo(EXPECTED_CHECKSUM);
  }

  @Test
  void repeatedResetsAndReplacementMarksRestoreDigestSnapshots() throws IOException {
    instance.read();
    instance.mark(3);
    instance.readAllBytes();
    instance.reset();
    instance.readAllBytes();
    instance.reset();
    instance.read();
    instance.mark(1);
    instance.read();
    instance.reset();
    assertThat(instance.read()).isEqualTo(3);
    assertThat(Hex.encodeHexString(instance.getDigest())).isEqualTo(EXPECTED_CHECKSUM);
  }

  @Test
  void unsupportedMarkIsIgnoredAndResetFails() {
    var input = mock(InputStream.class);
    var stream = new Sha256DigestCalculatingInputStream(input);
    assertThat(stream.markSupported()).isFalse();
    stream.mark(10);
    verify(input, never()).mark(anyInt());
    assertThatThrownBy(stream::reset).isInstanceOf(IOException.class).hasMessage("mark/reset not supported");
  }

  @Test
  void availableAndCloseDelegateToUnderlyingStream() throws IOException {
    var input = mock(InputStream.class);
    when(input.available()).thenReturn(42);
    var stream = new Sha256DigestCalculatingInputStream(input);
    assertThat(stream.available()).isEqualTo(42);
    stream.close();
    verify(input).close();
  }

  @Test
  void ioFailuresPropagateWithoutUpdatingDigest() throws IOException {
    var input = mock(InputStream.class);
    var failure = new IOException("read failed");
    when(input.read()).thenThrow(failure);
    when(input.read(any(byte[].class), anyInt(), anyInt())).thenThrow(failure);
    var stream = new Sha256DigestCalculatingInputStream(input);
    assertThatThrownBy(stream::read).isSameAs(failure);
    assertThatThrownBy(() -> stream.read(new byte[3], 0, 3)).isSameAs(failure);
    assertThatThrownBy(() -> stream.skip(3)).isSameAs(failure);
    assertThat(Hex.encodeHexString(stream.getDigest())).isEqualTo(INITIAL_CHECKSUM);
  }

  @Test
  void availableResetAndCloseFailuresPropagate() throws IOException {
    var input = mock(InputStream.class);
    var failure = new IOException("delegate failed");
    when(input.markSupported()).thenReturn(true);
    when(input.available()).thenThrow(failure);
    doThrow(failure).when(input).reset();
    doThrow(failure).when(input).close();
    var stream = new Sha256DigestCalculatingInputStream(input);
    assertThatThrownBy(stream::available).isSameAs(failure);
    assertThatThrownBy(stream::reset).isSameAs(failure);
    assertThatThrownBy(stream::close).isSameAs(failure);
  }

  @Test
  void nonCloneableDigestDisablesMarkAndReset() throws Exception {
    var digest = mock(MessageDigest.class);
    when(digest.clone()).thenThrow(new CloneNotSupportedException());
    try (var factory = mockStatic(MessageDigest.class)) {
      factory.when(() -> MessageDigest.getInstance("SHA-256")).thenReturn(digest);
      var stream = new Sha256DigestCalculatingInputStream(new ByteArrayInputStream(new byte[] {1}));
      assertThat(stream.markSupported()).isFalse();
      stream.mark(1);
      assertThat(stream.read()).isEqualTo(1);
      verify(digest).update((byte) 1);
      assertThatThrownBy(stream::reset).isInstanceOf(IOException.class);
    }
  }

  @Test
  void unavailableSha256PreservesCause() {
    var failure = new NoSuchAlgorithmException("unavailable");
    try (var factory = mockStatic(MessageDigest.class)) {
      factory.when(() -> MessageDigest.getInstance("SHA-256")).thenThrow(failure);
      assertThatThrownBy(() -> new Sha256DigestCalculatingInputStream(InputStream.nullInputStream()))
          .isInstanceOf(IllegalStateException.class).hasCause(failure);
    }
  }

  @Test
  void cloningFailureAfterCapabilityCheckPreservesCause() throws Exception {
    var digest = mock(MessageDigest.class);
    var failure = new CloneNotSupportedException("clone failed");
    when(digest.clone()).thenReturn(digest).thenThrow(failure);
    try (var factory = mockStatic(MessageDigest.class)) {
      factory.when(() -> MessageDigest.getInstance("SHA-256")).thenReturn(digest);
      var stream = new Sha256DigestCalculatingInputStream(new ByteArrayInputStream(new byte[0]));
      assertThatThrownBy(() -> stream.mark(1)).isInstanceOf(IllegalStateException.class).hasCause(failure);
    }
  }
}
