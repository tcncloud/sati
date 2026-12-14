package com.tcn.exile.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import build.buf.gen.tcnapi.exile.gate.v3.CallServiceGrpc;
import build.buf.gen.tcnapi.exile.gate.v3.TransferRequest;
import build.buf.gen.tcnapi.exile.gate.v3.TransferResponse;
import io.grpc.ManagedChannel;
import io.grpc.Server;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.stub.StreamObserver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class CallServiceTest {

  private static final String SERVER_NAME = "call-service-test";

  private Server server;
  private ManagedChannel channel;
  private Gate gate;

  @BeforeEach
  void setUp() throws Exception {
    gate = new Gate();
    server = InProcessServerBuilder.forName(SERVER_NAME).addService(gate).build().start();
    channel = InProcessChannelBuilder.forName(SERVER_NAME).build();
  }

  @AfterEach
  void tearDown() {
    channel.shutdownNow();
    server.shutdownNow();
  }

  @Test
  void outboundTransferSendsTheCallerId() {
    new CallService(channel)
        .transfer("A1", "WARM", "START", null, "+15551230000", "+15559870000", null);

    var outbound = gate.lastRequest.getOutbound();
    assertEquals("+15551230000", outbound.getPhoneNumber());
    assertTrue(outbound.hasCallerId());
    assertEquals("+15559870000", outbound.getCallerId());
  }

  @Test
  void outboundTransferWithoutCallerIdSendsNone() {
    new CallService(channel).transfer("A1", "COLD", "START", null, "+15551230000", null);

    assertFalse(gate.lastRequest.getOutbound().hasCallerId());
  }

  @Test
  void outboundTransferWithBlankCallerIdSendsNone() {
    new CallService(channel).transfer("A1", "COLD", "START", null, "+15551230000", " ", null);

    assertFalse(gate.lastRequest.getOutbound().hasCallerId());
  }

  static class Gate extends CallServiceGrpc.CallServiceImplBase {
    volatile TransferRequest lastRequest;

    @Override
    public void transfer(
        TransferRequest request, StreamObserver<TransferResponse> responseObserver) {
      lastRequest = request;
      responseObserver.onNext(TransferResponse.getDefaultInstance());
      responseObserver.onCompleted();
    }
  }
}
