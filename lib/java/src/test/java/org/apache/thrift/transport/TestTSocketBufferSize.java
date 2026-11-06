/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements. See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership. The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License. You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */

package org.apache.thrift.transport;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.thrift.TConfiguration;
import org.junit.jupiter.api.Test;

public class TestTSocketBufferSize {

  /** Records the largest read request and the first write size the buffered streams issue. */
  private static final class SpySocket extends Socket {
    final AtomicInteger readRequest = new AtomicInteger();
    final AtomicInteger firstWrite = new AtomicInteger();

    @Override
    public InputStream getInputStream() throws java.io.IOException {
      InputStream in = super.getInputStream();
      return new InputStream() {
        @Override
        public int read() throws java.io.IOException {
          return in.read();
        }

        @Override
        public int read(byte[] b, int off, int len) throws java.io.IOException {
          readRequest.set(len);
          return in.read(b, off, len);
        }
      };
    }

    @Override
    public OutputStream getOutputStream() throws java.io.IOException {
      OutputStream out = super.getOutputStream();
      return new OutputStream() {
        @Override
        public void write(int b) throws java.io.IOException {
          firstWrite.compareAndSet(0, 1);
          out.write(b);
        }

        @Override
        public void write(byte[] b, int off, int len) throws java.io.IOException {
          firstWrite.compareAndSet(0, len);
          out.write(b, off, len);
        }
      };
    }
  }

  /** Connects a SpySocket to a local server, returns the accepted peer. */
  private static Socket connect(ServerSocket server, SpySocket spy) throws Exception {
    spy.connect(new java.net.InetSocketAddress("localhost", server.getLocalPort()));
    return server.accept();
  }

  /** Writes 200 bytes from the peer, reads one byte through the TSocket, returns the read size. */
  private static int readRequestSize(TSocket socket, SpySocket spy, Socket peer) throws Exception {
    peer.getOutputStream().write(new byte[200]);
    peer.getOutputStream().flush();
    socket.read(new byte[1], 0, 1);
    return spy.readRequest.get();
  }

  @Test
  public void testDefaultBufferSizeIsUnchanged() throws Exception {
    try (ServerSocket server = new ServerSocket(0);
        SpySocket spy = new SpySocket();
        Socket peer = connect(server, spy)) {
      TSocket socket = new TSocket(spy);
      assertEquals(8192, socket.getBufferSize());
      assertEquals(8192, readRequestSize(socket, spy, peer));
    }
    try (ServerSocket server = new ServerSocket(0)) {
      TSocket socket = new TSocket("localhost", server.getLocalPort());
      assertEquals(8192, socket.getBufferSize());
      socket.open();
      try (Socket peer = server.accept()) {
        socket.write(new byte[100]);
        peer.setSoTimeout(200);
        assertThrows(java.net.SocketTimeoutException.class, () -> peer.getInputStream().read());
      } finally {
        socket.close();
      }
    }
  }

  @Test
  public void testCustomBufferSizeAfterOpen() throws Exception {
    try (ServerSocket server = new ServerSocket(0)) {
      TSocket socket =
          new TSocket(new TConfiguration(), "localhost", server.getLocalPort(), 0, 0, 64);
      assertEquals(64, socket.getBufferSize());
      socket.open();
      try (Socket peer = server.accept()) {
        // A write at least as large as the output buffer bypasses it, so no flush is needed.
        byte[] message = new byte[300];
        for (int i = 0; i < message.length; i++) {
          message[i] = (byte) i;
        }
        socket.write(message);
        peer.setSoTimeout(5000);
        byte[] received = new byte[message.length];
        int off = 0;
        while (off < received.length) {
          off += peer.getInputStream().read(received, off, received.length - off);
        }
        assertArrayEquals(message, received);
      } finally {
        socket.close();
      }
    }
  }

  @Test
  public void testCustomBufferSizeForExistingSocket() throws Exception {
    try (ServerSocket server = new ServerSocket(0);
        SpySocket spy = new SpySocket();
        Socket peer = connect(server, spy)) {
      TSocket socket = new TSocket(spy, 64);
      assertEquals(64, socket.getBufferSize());
      assertEquals(64, readRequestSize(socket, spy, peer));
      socket.write(new byte[64]);
      assertEquals(64, spy.firstWrite.get());
    }
  }

  @Test
  public void testRejectsNonPositiveBufferSize() throws Exception {
    assertThrows(
        IllegalArgumentException.class,
        () -> new TSocket(new TConfiguration(), "localhost", 9090, 0, 0, 0));
    assertThrows(
        IllegalArgumentException.class,
        () -> new TSocket(new TConfiguration(), "localhost", 9090, 0, 0, -1));
    assertThrows(IllegalArgumentException.class, () -> new TSocket(new Socket(), 0));
    assertThrows(IllegalArgumentException.class, () -> new TSocket(new Socket(), -5));
  }
}
