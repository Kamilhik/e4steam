package link.e4steam;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.function.Predicate;

/** Bridges the command permission API replaced in Minecraft 26.1. */
public final class CommandPermissionCompat {
    private CommandPermissionCompat() {
    }

    /** Preserve the server-side owner check using Fabric 26.4's supported wrapper. */
    @SuppressWarnings("unchecked")
    public static <T> Predicate<T> commandPredicate(Predicate<T> original) {
        try {
            ClassLoader loader = CommandPermissionCompat.class.getClassLoader();
            Class<?> api = Class.forName("net.fabricmc.fabric.api.permission.v1.PermissionPredicates", true, loader);
            Class<?> contextType = Class.forName("net.fabricmc.fabric.api.permission.v1.PermissionContext", true, loader);
            Class<?> keyType = Class.forName("net.fabricmc.fabric.api.permission.v1.PermissionContext$Key", true, loader);
            Object key = contextType.getField("COMMAND_SOURCE_STACK").get(null);
            Method getter = contextType.getMethod("get", keyType);
            Predicate<Object> check = context -> {
                try {
                    Object source = getter.invoke(context, key);
                    return source != null && original.test((T) source);
                } catch (ReflectiveOperationException | ClassCastException failure) {
                    return false;
                }
            };
            // This fallback controls client-side command parsing only. The server
            // still runs the original predicate against its actual command source.
            return (Predicate<T>) api.getMethod("custom", Predicate.class, boolean.class).invoke(null, check, true);
        } catch (ClassNotFoundException absentOnNeoForge) {
            return original;
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Fabric command permission integration unavailable", failure);
        }
    }

    /** A vanilla serializable check for console/admin-only dedicated commands. */
    @SuppressWarnings("unchecked")
    static <T> Predicate<T> ownerPredicate() {
        try {
            ClassLoader loader = CommandPermissionCompat.class.getClassLoader();
            Class<?> permission = Class.forName("net.minecraft.server.permissions.Permission", true, loader);
            Class<?> check = Class.forName("net.minecraft.server.permissions.PermissionCheck", true, loader);
            Class<?> require = Class.forName("net.minecraft.server.permissions.PermissionCheck$Require", true, loader);
            Class<?> provider = Class.forName("net.minecraft.server.permissions.PermissionProviderCheck", true, loader);
            Object owner = Class.forName("net.minecraft.server.permissions.Permissions", true, loader).getField("COMMANDS_OWNER").get(null);
            return (Predicate<T>) provider.getConstructor(check).newInstance(require.getConstructor(permission).newInstance(owner));
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Minecraft owner permission check unavailable", failure);
        }
    }

    @SuppressWarnings("unchecked")
    static com.mojang.brigadier.arguments.ArgumentType<String> wordArgument() {
        try {
            Class<?> type = Class.forName("net.minecraft.commands.arguments.StringArgument", true,
                    CommandPermissionCompat.class.getClassLoader());
            return (com.mojang.brigadier.arguments.ArgumentType<String>) type.getMethod("word").invoke(null);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Minecraft serializable word argument unavailable", failure);
        }
    }

    static boolean hasPermission(Object source, int level) {
        if (source == null) return false;
        if (level <= 0) return true;

        Boolean legacy = invokeLegacyPermission(source, level);
        if (legacy != null) return legacy;

        Boolean modern = invokeModernPermission(source, level);
        if (modern != null) return modern;
        return false;
    }

    private static Boolean invokeLegacyPermission(Object source, int level) {
        try {
            Method method = source.getClass().getMethod("hasPermission", int.class);
            return (Boolean) method.invoke(source, level);
        } catch (NoSuchMethodException ignored) {
            return null;
        } catch (IllegalAccessException | InvocationTargetException | ClassCastException failure) {
            return false;
        }
    }

    private static Boolean invokeModernPermission(Object source, int level) {
        Object permissionSet = invokeNoArgs(source, "permissions");
        if (permissionSet == null) return null;

        try {
            ClassLoader loader = source.getClass().getClassLoader();
            Class<?> permissionsClass = Class.forName(
                    "net.minecraft.server.permissions.Permissions", true, loader);
            String fieldName;
            if (level >= 4) {
                fieldName = "COMMANDS_OWNER";
            } else if (level == 3) {
                fieldName = "COMMANDS_ADMIN";
            } else if (level == 2) {
                fieldName = "COMMANDS_GAMEMASTER";
            } else {
                fieldName = "COMMANDS_MODERATOR";
            }
            Field field = permissionsClass.getField(fieldName);
            Object permission = field.get(null);
            for (Method method : permissionSet.getClass().getMethods()) {
                if (!method.getName().equals("hasPermission")
                        || method.getParameterCount() != 1
                        || !method.getParameterTypes()[0].isInstance(permission)) {
                    continue;
                }
                return (Boolean) method.invoke(permissionSet, permission);
            }
            return null;
        } catch (ClassNotFoundException | NoSuchFieldException ignored) {
            return null;
        } catch (IllegalAccessException | InvocationTargetException | ClassCastException failure) {
            return false;
        }
    }

    private static Object invokeNoArgs(Object target, String methodName) {
        try {
            return target.getClass().getMethod(methodName).invoke(target);
        } catch (NoSuchMethodException | IllegalAccessException | InvocationTargetException failure) {
            return null;
        }
    }
}
