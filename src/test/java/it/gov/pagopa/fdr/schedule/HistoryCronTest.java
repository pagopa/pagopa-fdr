package it.gov.pagopa.fdr.schedule;

import static it.gov.pagopa.fdr.test.util.AppConstantTestHelper.FLOW_DATE;
import static it.gov.pagopa.fdr.test.util.TestUtil.validFlowToHistory;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import io.quarkus.hibernate.orm.panache.PanacheQuery;
import io.quarkus.test.InjectMock;
import io.quarkus.test.junit.QuarkusTest;
import it.gov.pagopa.fdr.repository.FlowToHistoryRepository;
import it.gov.pagopa.fdr.repository.entity.FlowToHistoryEntity;
import it.gov.pagopa.fdr.storage.HistoryBlobStorageService;
import it.gov.pagopa.fdr.test.util.TestUtil;
import jakarta.inject.Inject;
import java.io.IOException;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@QuarkusTest
class HistoryCronTest {

  @InjectMock FlowToHistoryRepository flowToHistoryRepository;

  @InjectMock HistoryBlobStorageService historyBlobStorageService;

  @Inject HistoryCron historyCron;
  @ConfigProperty(name = "schedule.history.retries")
  int maxRetries;


  @Test
  void execute() throws IOException {
    String dynamicFlowName = TestUtil.getDynamicFlowName();

    @SuppressWarnings("unchecked")
    PanacheQuery<FlowToHistoryEntity> flowToHistory =
        mock(PanacheQuery.class);

    when(flowToHistory.list())
        .thenReturn(List.of(validFlowToHistory(dynamicFlowName)));

    TestUtil.pspSunnyDay(dynamicFlowName, FLOW_DATE);

    when(flowToHistoryRepository.findTopNEntitiesOrderByCreated(
        anyInt(), anyInt()))
        .thenReturn(flowToHistory);

    doNothing()
        .when(flowToHistoryRepository)
        .persist(any(FlowToHistoryEntity.class));

    historyCron.execute();

    InOrder inOrder =
        inOrder(historyBlobStorageService, flowToHistoryRepository);

    inOrder.verify(historyBlobStorageService)
        .saveJsonFile(any(), any(FlowToHistoryEntity.class));

    inOrder.verify(flowToHistoryRepository)
        .deleteById(anyLong());
  }

  @Test
  void execute_uploadFailure_shouldNotDeleteHistoryRecord() throws IOException {

    String dynamicFlowName = TestUtil.getDynamicFlowName();

    FlowToHistoryEntity entity =
        validFlowToHistory(dynamicFlowName);

    @SuppressWarnings("unchecked")
    PanacheQuery<FlowToHistoryEntity> flowToHistory =
        mock(PanacheQuery.class);

    when(flowToHistory.list())
        .thenReturn(List.of(entity));

    TestUtil.pspSunnyDay(dynamicFlowName, FLOW_DATE);

    when(flowToHistoryRepository.findTopNEntitiesOrderByCreated(
        anyInt(), anyInt()))
        .thenReturn(flowToHistory);

    doNothing()
        .when(flowToHistoryRepository)
        .persist(any(FlowToHistoryEntity.class));

    RuntimeException uploadError =
        new RuntimeException("Azure Blob upload failed");

    doThrow(uploadError)
        .when(historyBlobStorageService)
        .saveJsonFile(any(), any(FlowToHistoryEntity.class));

    assertDoesNotThrow(() -> historyCron.execute());

    verify(historyBlobStorageService)
        .saveJsonFile(any(), any(FlowToHistoryEntity.class));

    verify(flowToHistoryRepository, never())
        .deleteById(anyLong());
  }
  @Test
  void execute_uploadFailure_shouldUpdateRetries() throws IOException {

    String dynamicFlowName = TestUtil.getDynamicFlowName();

    FlowToHistoryEntity entity =
        validFlowToHistory(dynamicFlowName);

    entity.setRetries(0);

    @SuppressWarnings("unchecked")
    PanacheQuery<FlowToHistoryEntity> flowToHistory =
        mock(PanacheQuery.class);

    when(flowToHistory.list())
        .thenReturn(List.of(entity));

    TestUtil.pspSunnyDay(dynamicFlowName, FLOW_DATE);

    when(flowToHistoryRepository.findTopNEntitiesOrderByCreated(
        anyInt(), anyInt()))
        .thenReturn(flowToHistory);

    doNothing()
        .when(flowToHistoryRepository)
        .persist(any(FlowToHistoryEntity.class));

    doThrow(new RuntimeException("Azure Blob upload failed"))
        .when(historyBlobStorageService)
        .saveJsonFile(any(), any(FlowToHistoryEntity.class));

    assertDoesNotThrow(() -> historyCron.execute());

    assertEquals(1, entity.getRetries());
    assertNull(entity.getLockUntil());
    assertNotNull(entity.getLastExecution());

    verify(flowToHistoryRepository, never())
        .deleteById(anyLong());
  }
  @Test
  void execute_maxRetriesReached() throws IOException {

    String dynamicFlowName = TestUtil.getDynamicFlowName();

    FlowToHistoryEntity entity =
        validFlowToHistory(dynamicFlowName);

    entity.setRetries(maxRetries - 1);

    @SuppressWarnings("unchecked")
    PanacheQuery<FlowToHistoryEntity> flowToHistory =
        mock(PanacheQuery.class);

    when(flowToHistory.list())
        .thenReturn(List.of(entity));

    TestUtil.pspSunnyDay(dynamicFlowName, FLOW_DATE);

    when(flowToHistoryRepository.findTopNEntitiesOrderByCreated(
        anyInt(), anyInt()))
        .thenReturn(flowToHistory);

    doNothing()
        .when(flowToHistoryRepository)
        .persist(any(FlowToHistoryEntity.class));

    doThrow(new RuntimeException("Azure Blob upload failed"))
        .when(historyBlobStorageService)
        .saveJsonFile(any(), any(FlowToHistoryEntity.class));

    assertDoesNotThrow(() -> historyCron.execute());

    assertEquals(maxRetries, entity.getRetries());
    assertNull(entity.getLockUntil());
    assertNotNull(entity.getLastExecution());

    verify(historyBlobStorageService)
        .saveJsonFile(any(), any(FlowToHistoryEntity.class));

    verify(flowToHistoryRepository, never())
        .deleteById(anyLong());
  }

  @Test
  void execute_uploadFailure_shouldContinueProcessingNextFlow()
      throws IOException {

    String firstFlowName = TestUtil.getDynamicFlowName();
    String secondFlowName;

    do {
      secondFlowName = TestUtil.getDynamicFlowName();
    } while (firstFlowName.equals(secondFlowName));

    assertNotEquals(firstFlowName, secondFlowName);
    FlowToHistoryEntity firstEntity =
        validFlowToHistory(firstFlowName);

    FlowToHistoryEntity secondEntity =
        validFlowToHistory(secondFlowName);

    firstEntity.setRetries(0);

    @SuppressWarnings("unchecked")
    PanacheQuery<FlowToHistoryEntity> flowToHistory =
        mock(PanacheQuery.class);

    when(flowToHistory.list())
        .thenReturn(List.of(firstEntity, secondEntity));

    TestUtil.pspSunnyDay(firstFlowName, FLOW_DATE);
    TestUtil.pspSunnyDay(secondFlowName, FLOW_DATE);

    when(flowToHistoryRepository.findTopNEntitiesOrderByCreated(
        anyInt(), anyInt()))
        .thenReturn(flowToHistory);

    doNothing()
        .when(flowToHistoryRepository)
        .persist(any(FlowToHistoryEntity.class));

    doThrow(new RuntimeException("Azure Blob upload failed"))
        .when(historyBlobStorageService)
        .saveJsonFile(any(), same(firstEntity));

    assertDoesNotThrow(() -> historyCron.execute());

    InOrder inOrder =
        inOrder(historyBlobStorageService, flowToHistoryRepository);

    inOrder.verify(historyBlobStorageService)
        .saveJsonFile(any(), same(firstEntity));

    inOrder.verify(historyBlobStorageService)
        .saveJsonFile(any(), same(secondEntity));

    inOrder.verify(flowToHistoryRepository)
        .deleteById(secondEntity.getId());

    verify(flowToHistoryRepository, times(1))
        .deleteById(anyLong());

    assertEquals(1, firstEntity.getRetries());
    assertNull(firstEntity.getLockUntil());
    assertNotNull(firstEntity.getLastExecution());
  }
}
