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

public final class FirmwareOperationsBinaryTest {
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

    @Test public void experimentFromIndependentJavaConsumer() throws Exception {
        DiscoveredDevice d = new DiscoveredDevice("synthetic-java", null, -30);
        String interval = frame(0x28,11,1,0,30);
        String on = frame(0x8a,1,30);
        String[] head = { frame(0x22), frame(0x27), frame(0x41) };
        List<ReplayExchange> exchanges = Arrays.asList(
            exchange(head[0], frame(0x22,0,1,2,3,4,5)),
            exchange(head[1], frame(0x27,0,1,3,4,0x26,0x11,0x13)),
            exchange(head[2], frame(0x41,0x26,0x12,9,10,0,0)),
            exchange(frame(0x60,0,0,0,0,0,0,0,0,0,0,0,0,0,1), "60ff"),
            exchange(frame(4), frame(4)),
            exchange(frame(3,0,0,0,0,0,0,0,0,0,0,0,0,0,0x81),frame(3)),
            exchange(frame(4),frame(4,0,0,0,0,0,0,0,0,0,0,0,0,0,1)),
            exchange(on,frame(0x8a,1)),
            exchange(interval,"8d" + String.join("",Collections.nCopies(46,"00")) + "8d",frame(0x28,11)),
            exchange(frame(0x28,11,0,0,30),frame(0x28,11)),
            exchange(frame(0x8a),frame(0x8a)),
            exchange(frame(0x5c,0,0,0,0,0,0,0,0,0,0,0,0,0,1),"5cff"),
            exchange(frame(0x19,5),frame(0x19)),
            exchange(frame(0x19,1),frame(0x19,1)),
            exchange(frame(0x19,5),frame(0x19,1)),
            exchange(frame(0x19,4),frame(0x19,1)),
            exchange(frame(0x19,5),frame(0x19)),
            exchange(frame(0x5c,0,0,0,0,0,0,0,0,0,0,0,0,0,1),"5cff")
        );
        ReplayBLETransport replay = new ReplayBLETransport(d,exchanges);
        java.io.File dir = Files.createTempDirectory("somaloop-firmware-binary").toFile();
        SomaLoopClient client = new SomaLoopClient(replay,dir);
        try (SomaLoopJava sdk = new SomaLoopJava(client, Runnable::run)) {
            FirmwareOperationsBinaryTest.<Unit>await(cb -> sdk.connect(d,cb));
            ExperimentalRawHistoryPage page = await(cb -> sdk.readExperimentalRawHistory(ExperimentalRawHistoryKind.singleSpO2,false,true,cb));
            assertTrue(page.getComplete());
            ExperimentalAllDayHeartRateReadback setting = await(cb -> sdk.setExperimentalAllDayHeartRate(true,true,cb));
            assertTrue(setting.getSettingMatched());
            ExperimentalDeviceHRVObservation observation = await(cb -> sdk.measureExperimentalDeviceHRV(30,true,cb));
            assertEquals("insufficientData",observation.getResult().getQuality());
            ExperimentalSportSessionResult session = await(cb -> sdk.runExperimentalSportSession(0,1,true,cb));
            assertTrue(session.getStoppedAndIdle());assertTrue(session.getHistoryComplete());
            replay.assertComplete();
        } finally {
            BuildersKt.runBlocking(EmptyCoroutineContext.INSTANCE,(scope, continuation) -> client.shutdown(continuation));
            kotlin.io.FilesKt.deleteRecursively(dir);
        }
    }
}
