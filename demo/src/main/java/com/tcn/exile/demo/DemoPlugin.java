package com.tcn.exile.demo;

import com.tcn.exile.handler.PluginBase;
import com.tcn.exile.handler.RecordSink;
import com.tcn.exile.model.*;
import com.tcn.exile.model.event.*;
import com.tcn.exile.service.ConfigService;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Demo plugin that validates config, returns stub job data, and logs events. Extends {@link
 * PluginBase} which provides default implementations for logs, diagnostics, info, shutdown, and log
 * level control.
 *
 * <p>Simulates a slow backend by sleeping on each event, with a bounded pipeline controlled by a
 * semaphore. The {@link #availableCapacity()} override tells sati how many more events we can
 * accept, which drives credit-based backpressure against the gate server.
 */
public class DemoPlugin extends PluginBase {

  private static final Logger log = LoggerFactory.getLogger(DemoPlugin.class);
  private volatile boolean configured = false;

  // Simulated processing pipeline — bounded at maxDepth concurrent events.
  private final int maxDepth;
  private final int processingDelayMs;
  private final Semaphore pipeline;
  private final AtomicLong eventsReceived = new AtomicLong();
  private final AtomicLong eventsCompleted = new AtomicLong();
  private final AtomicLong eventsFailed = new AtomicLong();

  public DemoPlugin() {
    this(10, 50); // default: 10 concurrent slots, 50ms simulated processing
  }

  public DemoPlugin(int maxDepth, int processingDelayMs) {
    this.maxDepth = maxDepth;
    this.processingDelayMs = processingDelayMs;
    this.pipeline = new Semaphore(maxDepth);
  }

  /** Returns how many more events we can accept right now. Drives sati's credit flow control. */
  @Override
  public int availableCapacity() {
    if (!configured) return 0;
    return pipeline.availablePermits();
  }

  /** Pipeline stats for the status endpoint. */
  public Map<String, Object> pipelineStats() {
    return Map.of(
        "maxDepth", maxDepth,
        "availablePermits", pipeline.availablePermits(),
        "received", eventsReceived.get(),
        "completed", eventsCompleted.get(),
        "failed", eventsFailed.get(),
        "inPipeline", eventsReceived.get() - eventsCompleted.get() - eventsFailed.get(),
        "processingDelayMs", processingDelayMs);
  }

  /** Simulate slow processing: acquire a pipeline slot, sleep, release. */
  private void simulateProcessing(String eventType, String id) throws Exception {
    eventsReceived.incrementAndGet();
    pipeline.acquire();
    try {
      Thread.sleep(processingDelayMs);
      eventsCompleted.incrementAndGet();
    } catch (Exception e) {
      eventsFailed.incrementAndGet();
      throw e;
    } finally {
      pipeline.release();
    }
  }

  // --- Config ---

  @Override
  public boolean onConfig(ConfigService.ClientConfiguration config) {
    log.info(
        "Plugin received config (org={}, configName={}, payloadKeys={})",
        config.orgId(),
        config.configName(),
        config.configPayload() != null ? config.configPayload().keySet() : "null");
    // In a real plugin, you would parse config.configPayload() for DB credentials,
    // initialize the connection pool, and return false if it fails.
    if (config.configPayload() == null || config.configPayload().isEmpty()) {
      configured = false;
      return false;
    }
    configured = true;
    return true;
  }

  @Override
  public String pluginName() {
    return "demo";
  }

  // --- Jobs ---

  @Override
  public List<Pool> listPools(String orgId) {
    log.info("listPools called org={}", orgId);
    return List.of(
        new Pool("pool-1", "Demo Campaign A", Pool.PoolStatus.READY, 150),
        new Pool("pool-2", "Demo Campaign B", Pool.PoolStatus.NOT_READY, 0));
  }

  @Override
  public Pool getPoolStatus(String orgId, String poolId) {
    log.info("getPoolStatus called org={} pool={}", orgId, poolId);
    return new Pool(poolId, "Demo Pool", Pool.PoolStatus.READY, 42);
  }

  @Override
  public Page<DataRecord> getPoolRecords(
      String orgId, String poolId, String pageToken, int pageSize) {
    log.info(
        "getPoolRecords called org={} pool={} page={} size={}", orgId, poolId, pageToken, pageSize);
    return new Page<>(
        List.of(
            new DataRecord(poolId, "rec-1", Map.of("name", "John Doe", "phone", "+15551234567")),
            new DataRecord(poolId, "rec-2", Map.of("name", "Jane Smith", "phone", "+15559876543"))),
        "");
  }

  /**
   * Streams the whole pool, one record at a time, with no paging. Returning {@code false} (having
   * sent nothing) falls back to {@link #getPoolRecords}. A plugin only needs one of the two.
   */
  @Override
  public boolean streamPoolRecords(String orgId, String poolId, RecordSink sink) throws Exception {
    log.info("streamPoolRecords called org={} pool={}", orgId, poolId);
    sink.send(new DataRecord(poolId, "rec-1", Map.of("name", "John Doe", "phone", "+15551234567")));
    sink.send(
        new DataRecord(poolId, "rec-2", Map.of("name", "Jane Smith", "phone", "+15559876543")));
    return true;
  }

  @Override
  public Page<DataRecord> searchRecords(
      String orgId, List<Filter> filters, String pageToken, int pageSize) {
    log.info("searchRecords called org={} with {} filters", orgId, filters.size());
    return new Page<>(
        List.of(
            new DataRecord("pool-1", "rec-1", Map.of("name", "Search Result", "matched", true))),
        "");
  }

  @Override
  public List<Field> getRecordFields(
      String orgId, String poolId, String recordId, List<String> fieldNames, List<Filter> filters) {
    log.info(
        "getRecordFields called org={} {}/{} fields={} filters={}",
        orgId,
        poolId,
        recordId,
        fieldNames,
        filters);
    return List.of(
        new Field("first_name", "John", poolId, recordId),
        new Field("last_name", "Doe", poolId, recordId),
        new Field("balance", "1250.00", poolId, recordId));
  }

  @Override
  public boolean setRecordFields(
      String orgId, String poolId, String recordId, List<Field> fields, List<Filter> filters) {
    log.info(
        "setRecordFields called org={} {}/{} with {} fields, filters={}",
        orgId,
        poolId,
        recordId,
        fields.size(),
        filters);
    return true;
  }

  @Override
  public String createPayment(
      String orgId, String poolId, String recordId, Map<String, Object> paymentData) {
    log.info("createPayment called org={} {}/{}: {}", orgId, poolId, recordId, paymentData);
    return "PAY-" + System.currentTimeMillis();
  }

  @Override
  public DataRecord popAccount(
      String orgId,
      String poolId,
      String recordId,
      String partnerAgentId,
      long callSid,
      CallType callType,
      List<Filter> filters) {
    log.info(
        "popAccount called org={} {}/{} agent={} callSid={} callType={} filters={}",
        orgId,
        poolId,
        recordId,
        partnerAgentId,
        callSid,
        callType,
        filters);
    return new DataRecord(poolId, recordId, Map.of("name", "Popped Account", "status", "active"));
  }

  @Override
  public Map<String, Object> executeLogic(
      String orgId, String logicName, Map<String, Object> parameters) {
    log.info("executeLogic called org={}: {} params={}", orgId, logicName, parameters);
    return Map.of("result", "ok", "logic", logicName);
  }

  // --- Events (simulated slow processing with bounded pipeline) ---

  @Override
  public void onAgentCall(AgentCallEvent event) throws Exception {
    log.info("AgentCall: callSid={} type={}", event.callSid(), event.callType());
    simulateProcessing("AgentCall", String.valueOf(event.callSid()));
  }

  @Override
  public void onTelephonyResult(TelephonyResultEvent event) throws Exception {
    log.info("TelephonyResult: callSid={} status={}", event.callSid(), event.status());
    simulateProcessing("TelephonyResult", String.valueOf(event.callSid()));
  }

  @Override
  public void onAgentResponse(AgentResponseEvent event) throws Exception {
    log.info("AgentResponse: callSid={} key={}", event.callSid(), event.responseKey());
    simulateProcessing("AgentResponse", String.valueOf(event.callSid()));
  }

  @Override
  public void onTransferInstance(TransferInstanceEvent event) throws Exception {
    log.info("TransferInstance: id={}", event.transferInstanceId());
    simulateProcessing("TransferInstance", String.valueOf(event.transferInstanceId()));
  }

  @Override
  public void onCallRecording(CallRecordingEvent event) throws Exception {
    log.info("CallRecording: id={} callSid={}", event.recordingId(), event.callSid());
    simulateProcessing("CallRecording", String.valueOf(event.callSid()));
  }

  @Override
  public void onTask(TaskEvent event) throws Exception {
    log.info("Task: sid={} status={}", event.taskSid(), event.status());
    simulateProcessing("Task", String.valueOf(event.taskSid()));
  }

  @Override
  public void onPipelineResult(PipelineResultEvent event) throws Exception {
    log.info(
        "PipelineResult: name={} entrypoint={} records={} exchanges={}",
        event.name(),
        event.entrypointId(),
        event.recordCount(),
        event.exchanges().size());
    event
        .exchanges()
        .forEach(
            (id, ex) ->
                log.info(
                    "  exchange {}: status={} in={} out={} message={}",
                    id,
                    ex.status(),
                    ex.inputRecordCount(),
                    ex.outputRecordCount(),
                    ex.systemMessage()));
    simulateProcessing("PipelineResult", event.eventId());
  }

  @Override
  public void onTaskGroup(TaskGroupEvent event) throws Exception {
    log.info(
        "TaskGroup: id={} name={} state={} statusCode={}",
        event.taskGroupId(),
        event.name(),
        event.state(),
        event.statusCode());
    simulateProcessing("TaskGroup", event.taskGroupId());
  }

  @Override
  public void onMessageStatus(MessageStatusEvent event) throws Exception {
    log.info(
        "MessageStatus: ref={} status={} channel={} campaign={} to={} record={} metadata={}",
        event.messageRef(),
        event.status(),
        event.channel(),
        event.campaignSid(),
        event.customerAddress(),
        event.recordId(),
        event.metadata());
    simulateProcessing("MessageStatus", event.messageRef());
  }
}
