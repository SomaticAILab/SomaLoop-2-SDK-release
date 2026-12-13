package com.somaticai.somaloop.demo;

import com.somaticai.somaloop.*;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import kotlin.Unit;
import kotlin.coroutines.EmptyCoroutineContext;
import kotlinx.coroutines.BuildersKt;
import org.junit.Test;
import static org.junit.Assert.*;

public final class CalendarAuditTest {
    private static <T> T await(Consumer<SomaLoopJava.Callback<T>> submit) throws Exception {
        CompletableFuture<T> result = new CompletableFuture<>();
        submit.accept(new SomaLoopJava.Callback<T>() {
            public void onSuccess(T value) { result.complete(value); }
            public void onError(ErrorCode code, String message) {
                result.completeExceptionally(new AssertionError(code + " " + message));
            }
        });
        return result.get(8, TimeUnit.SECONDS);
    }

    private static String frame(int op, int... args) {
        byte[] data = new byte[16];
        data[0] = (byte) op;
        for (int i=0;i<args.length;i++) data[i+1] = (byte) args[i];
        for (int i=0;i<15;i++) data[15] += data[i];
        StringBuilder out = new StringBuilder();
        for (byte value : data) out.append(String.format("%02x", value & 255));
        return out.toString();
    }

    private static ReplayExchange exchange(String command, String... replies) {
        return new ReplayExchange(command, Arrays.asList(replies), false);
    }

    @Test public void calendarBoundary() throws Exception {
        DiscoveredDevice d = new DiscoveredDevice("synthetic",null,-45);
        String full=frame(0x62,0,0,0,0,0,0,0,0,0,0,0,0,0,1);
        String n="6203003312211359006501",s="6202003312211358006501",p="6201002612122200006501";
        ReplayExchange clock=exchange(frame(0x41),frame(0x41,0x26,0x12,0x13,8,0,0,1,244));
        ReplayBLETransport replay = new ReplayBLETransport(d,Arrays.asList(
          exchange(frame(0x22),frame(0x22,0,1,2,3,4,5)),
          exchange(frame(0x27),frame(0x27,0,0,8,8,0x26,6,4)),
          clock,clock,exchange(full,n,s,p,"62ff"),clock,exchange(full,n,s,"62ff"),clock,exchange(full,n,s,p,"62ff")));
        java.io.File dir = Files.createTempDirectory("calendar").toFile();
        SomaLoopClient client = new SomaLoopClient(replay,dir);
        try (SomaLoopJava sdk = new SomaLoopJava(client, Runnable::run)) {
            CalendarAuditTest.<Unit>await(cb -> sdk.connect(d,cb));
            HistorySyncResult a = await(cb->sdk.syncHistoryRecords(HistoryKind.temperature,new HistorySyncOptions(null,null,"audit",false,100,100,false,480),cb));
            assertTrue(a.getComplete());assertEquals(2026,a.getClock().getDeviceCalendar().getYear());
            assertEquals(3,a.getRecords().size());
            for(int i=0;i<3;i++)assertEquals(i==2?2026:2033,a.getRecords().get(i).getDeviceCalendar().getYear());
            assertNull(a.getCheckpoint().getDeviceAnchor());
            assertEquals(2,a.getCalendarReview().getFutureFingerprints().size());
            assertEquals(1,a.getRecordsForCalendarAggregation().size());
            assertEquals(p,a.getRecordsForCalendarAggregation().get(0).getRawHex());
            HistoryCheckpoint cp = a.getCheckpoint();
            HistoryCheckpoint old = new HistoryCheckpoint(1,cp.getDeviceIdentity(),cp.getKind(),cp.getClockEpoch(),
                cp.getSeenFingerprints(),a.getRecords().get(1).getDeviceCalendar(),"completeReadSecondNewestCalendar");
            HistorySyncResult b = await(cb->sdk.syncHistoryRecords(HistoryKind.temperature,new HistorySyncOptions(null,old,"audit",false,100,100,true,480),cb));
            assertTrue(b.getComplete());assertEquals("fullReadLocalFilter",b.getWireReadMode());
            assertTrue(b.getCalendarReview().getDiscardedAnchor());
            assertTrue(b.getCalendarReview().getAnchorUpdateBlocked());
            assertEquals(2,b.getDuplicateRecords());
            assertEquals(2,b.getCalendarReview().getFutureFingerprints().size());
            assertNull(b.getCheckpoint().getDeviceAnchor());
            assertNull(b.getCheckpoint().getAnchorSource());
            HistorySyncResult f = await(cb->sdk.syncHistoryRecords(HistoryKind.temperature,new HistorySyncOptions(null,a.getCheckpoint(),"audit"),cb));
            assertTrue(f.getComplete());assertEquals("fullReadLocalFilter",f.getWireReadMode());
            replay.assertComplete();
        }finally{
            BuildersKt.runBlocking(EmptyCoroutineContext.INSTANCE,(scope, continuation) -> client.shutdown(continuation));
            kotlin.io.FilesKt.deleteRecursively(dir);
        }
    }
}
