package com.shotzok.economy.money;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.economy.money.routing.MoneyRoutingGate;
import com.shotzok.economy.money.routing.MoneyRoutingInspector;
import com.shotzok.economy.money.routing.MoneyRoutingReport;
import com.shotzok.economy.money.routing.MoneyRoutingStatus;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Instant;
import java.util.List;
import java.util.logging.Logger;
import org.bukkit.Server;
import org.junit.jupiter.api.Test;

class ShotzokMoneyModuleRoutingTest {
    @Test
    void unexpectedInspectionFailuresInvalidateAPreviouslySafeRoutingDecision() {
        for (Throwable failure : List.of(
                new IllegalStateException("registry unavailable"),
                new NoClassDefFoundError("provider linkage changed"))) {
            MoneyRoutingGate gate = new MoneyRoutingGate();
            gate.update(new MoneyRoutingReport(
                    MoneyRoutingStatus.SAFE,
                    Instant.EPOCH,
                    List.of(),
                    List.of()));

            MoneyRoutingReport failed = ShotzokMoneyModule.inspectRoutingFailClosed(() -> {
                if (failure instanceof RuntimeException runtimeFailure) {
                    throw runtimeFailure;
                }
                throw (LinkageError) failure;
            });
            gate.update(failed);

            assertEquals(MoneyRoutingStatus.INDETERMINATE, gate.report().status());
            assertFalse(gate.report().safe());
            assertEquals(-1L, gate.capturePermit());
        }
    }

    @Test
    void pluginEventsCannotLatchTheExpectedPreCommandsIndeterminateState() throws Exception {
        ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        Server server = mock(Server.class);
        MoneyRoutingInspector inspector = mock(MoneyRoutingInspector.class);
        MoneyRoutingReport safe = new MoneyRoutingReport(
                MoneyRoutingStatus.SAFE,
                Instant.EPOCH,
                List.of(),
                List.of());
        when(plugin.getServer()).thenReturn(server);
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        when(server.isPrimaryThread()).thenReturn(true);
        when(inspector.inspect()).thenReturn(safe);

        ShotzokMoneyModule module = new ShotzokMoneyModule(plugin);
        setField(module, "routingInspector", inspector);
        refreshRouting(module);
        verify(inspector, never()).inspect();

        setField(module, "commandRoutesObserved", true);
        refreshRouting(module);
        verify(inspector).inspect();
        assertEquals(MoneyRoutingStatus.SAFE, module.routingReport().status());
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static void refreshRouting(ShotzokMoneyModule module) throws Exception {
        Method method = ShotzokMoneyModule.class.getDeclaredMethod(
                "refreshRouting",
                String.class);
        method.setAccessible(true);
        method.invoke(module, "test");
    }
}
