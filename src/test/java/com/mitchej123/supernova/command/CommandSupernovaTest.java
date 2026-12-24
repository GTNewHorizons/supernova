package com.mitchej123.supernova.command;

import net.minecraft.command.CommandException;
import net.minecraft.command.ICommandSender;
import net.minecraft.command.NumberInvalidException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.lang.reflect.Proxy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CommandSupernovaTest {

    private static ICommandSender senderWithLevel(int level) {
        return (ICommandSender) Proxy.newProxyInstance(ICommandSender.class.getClassLoader(), new Class<?>[] { ICommandSender.class }, (proxy, method, args) -> {
            if (method.getReturnType() == boolean.class) return (int) args[0] <= level;
            throw new UnsupportedOperationException(method.getName());
        });
    }

    @ParameterizedTest
    @CsvSource({ "colors,dump", "colors,reload", "translucency,dump", "translucency,reload" })
    void configFilesNeedLevelFour(String subcommand, String action) {
        final CommandException denied = assertThrows(CommandException.class,
            () -> new CommandSupernova(null).processCommand(senderWithLevel(3), new String[] { subcommand, action }));
        assertEquals("commands.generic.permission", denied.getMessage());
    }

    @Test
    void serverNeedsOpAndClientIsOpen() {
        assertEquals(2, new CommandSupernova(null).getRequiredPermissionLevel());
        assertEquals(0, new CommandSupernova(null, true).getRequiredPermissionLevel());
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void verifyRadiusIsLimited(boolean clientSide) {
        assertThrows(NumberInvalidException.class, () -> new CommandSupernova(null, clientSide).processCommand(senderWithLevel(4), new String[] { "verify", "5" }));
    }
}
