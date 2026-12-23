package com.bank.transfer.client;

import java.io.DataInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Her isteği {@code REFUSED_STREAM} ile geri çevirip sayar. gRPC sunucusu bunu isteyerek
 * üretemediği için HTTP/2 çerçeveleri elle yazılır. gRPC'nin kendi tekrarı açıksa istek ikinci kez
 * gelir.
 */
final class RefusingHttp2Server implements AutoCloseable {

  private static final int PREFACE_LENGTH = 24;
  private static final byte HEADERS = 1;
  private static final byte RST_STREAM = 3;
  private static final byte SETTINGS = 4;
  private static final byte ACK = 1;
  private static final int REFUSED_STREAM = 7;

  private final ServerSocket listener = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
  private final AtomicInteger requests = new AtomicInteger();

  RefusingHttp2Server() throws IOException {
    Thread.ofPlatform().daemon().start(this::accept);
  }

  String target() {
    return "dns:///127.0.0.1:" + listener.getLocalPort();
  }

  int requests() {
    return requests.get();
  }

  @Override
  public void close() throws IOException {
    listener.close();
  }

  private void accept() {
    try {
      while (true) {
        var client = listener.accept();
        Thread.ofPlatform().daemon().start(() -> serve(client));
      }
    } catch (IOException e) {
      // Sunucu kapandı.
    }
  }

  private void serve(Socket client) {
    try (client) {
      var in = new DataInputStream(client.getInputStream());
      in.readNBytes(PREFACE_LENGTH);
      send(client, SETTINGS, (byte) 0, 0, new byte[0]);
      while (true) {
        var length = in.readUnsignedByte() << 16 | in.readUnsignedShort();
        var type = in.readByte();
        var flags = in.readByte();
        var stream = in.readInt();
        in.readNBytes(length);
        if (type == SETTINGS && flags != ACK) {
          send(client, SETTINGS, ACK, 0, new byte[0]);
        } else if (type == HEADERS) {
          requests.incrementAndGet();
          var error = ByteBuffer.allocate(Integer.BYTES).putInt(REFUSED_STREAM).array();
          send(client, RST_STREAM, (byte) 0, stream, error);
        }
      }
    } catch (IOException e) {
      // İstemci ayrıldı.
    }
  }

  private static void send(Socket client, byte type, byte flags, int stream, byte[] payload)
      throws IOException {
    var frame = ByteBuffer.allocate(9 + payload.length);
    frame.put((byte) 0).putShort((short) payload.length).put(type).put(flags).putInt(stream);
    client.getOutputStream().write(frame.put(payload).array());
  }
}
