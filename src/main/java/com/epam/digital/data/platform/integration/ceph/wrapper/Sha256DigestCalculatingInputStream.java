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

import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import javax.annotation.concurrent.NotThreadSafe;

import lombok.extern.slf4j.Slf4j;

/**
 * Simple InputStream wrapper that examines the wrapped stream's contents as they are read and
 * calculates a SHA-256 digest. Instances are not thread-safe.
 */
@NotThreadSafe
@Slf4j
public class Sha256DigestCalculatingInputStream extends InputStream {

  private final InputStream is;

  /** SHA-256 digest for bytes consumed since construction or the last reset. */
  private MessageDigest digest;

  private final boolean digestCanBeCloned;

  /** Digest snapshot at the last mark; null when no mark has been made. */
  private MessageDigest digestLastMarked;

  /**
   * Wraps a stream without taking ownership of its lifecycle.
   * @param is stream whose consumed bytes are hashed
   */
  public Sha256DigestCalculatingInputStream(InputStream is) {
    this.is = is;
    digest = newDigest();
    digestCanBeCloned = canBeCloned(digest);
    if (is.markSupported() && !digestCanBeCloned) {
      log.debug(
          "Mark-and-reset disabled on SHA256 calculation because the digest implementation does not support cloning. "
              + "This will limit the SDK's ability to retry requests that failed. Consider pre-calculating the SHA256 "
              + "checksum for the request or switching to a security provider that supports message digest cloning.");
    }
  }

  private static MessageDigest newDigest() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is unavailable", e);
    }
  }

  private boolean canBeCloned(MessageDigest digest) {
    try {
      digest.clone();
      return true;
    } catch (CloneNotSupportedException e) {
      log.debug("Digest does not support cloning: {}", digest.getAlgorithm(), e);
      return false;
    }
  }

  private MessageDigest cloneFrom(MessageDigest from) {
    try {
      return (MessageDigest) from.clone();
    } catch (CloneNotSupportedException e) {
      throw new IllegalStateException("Message digest implementation does not support cloning.", e);
    }
  }

  /**
   * Finalizes and resets the digest; call once after the upload succeeds.
   * @return SHA-256 of the consumed bytes
   */
  public byte[] getDigest() {
    return digest.digest();
  }

  /** {@inheritDoc} */
  @Override
  public int available() throws IOException {
    return is.available();
  }

  /** {@inheritDoc} */
  @Override
  public boolean markSupported() {
    // Cloning of the digest is required to support restoring the prior state of the SHA256 calculation when
    // using mark() and reset(). If the digest doesn't support cloning, we have to disable mark/reset support.
    return is.markSupported() && digestCanBeCloned;
  }

  /** {@inheritDoc} */
  @Override
  public int read() throws IOException {
    int ch = is.read();
    if (ch != -1) {
      digest.update((byte) ch);
    }
    return ch;
  }

  /** {@inheritDoc} */
  @Override
  public int read(byte[] b, int off, int len) throws IOException {
    int ch = is.read(b, off, len);
    if (ch != -1) {
      digest.update(b, off, ch);
    }
    return ch;
  }

  /** {@inheritDoc} */
  @Override
  public long skip(long skipped) throws IOException {
    if (skipped <= 0) {
      return 0;
    }
    var buffer = new byte[(int) Math.min(skipped, 8192)];
    long remaining = skipped;
    while (remaining > 0) {
      int count = read(buffer, 0, (int) Math.min(remaining, buffer.length));
      if (count == -1) {
        break;
      }
      if (count == 0) {
        if (read() == -1) {
          break;
        }
        count = 1;
      }
      remaining -= count;
    }
    return skipped - remaining;
  }

  /** {@inheritDoc} */
  @Override
  public synchronized void mark(int readlimit) {
    if (markSupported()) {
      is.mark(readlimit);
      digestLastMarked = cloneFrom(digest);
    }
  }

  /** {@inheritDoc} */
  @Override
  public synchronized void reset() throws IOException {
    if (markSupported()) {
      is.reset();

      if (digestLastMarked == null) {
        digest = newDigest();
      } else {
        digest = cloneFrom(digestLastMarked);
      }
    } else {
      throw new IOException("mark/reset not supported");
    }
  }

  /** {@inheritDoc} */
  @Override
  public synchronized void close() throws IOException {
    is.close();
  }
}
