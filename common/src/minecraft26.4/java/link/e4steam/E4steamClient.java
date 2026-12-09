package link.e4steam;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import link.e4steam.steam.SteamAccessMode;
import link.e4steam.steam.SteamAddress;
import link.e4steam.steam.SteamDedicatedAddress;
import link.e4steam.steam.SteamClientApiAdapter;
import link.e4steam.steam.SteamRuntime;
import link.e4steam.steam.SteamSession;
import link.e4steam.internal.addon.AddonCandidate;
import link.e4steam.internal.api.CoreApiPlatform;
import link.e4steam.internal.api.RuntimeEnvironment;
import link.e4steam.api.runtime.RuntimeMode;
import link.e4steam.lan.ModernLanSettings;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.DisconnectedScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.commands.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.CompletionException;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public class E4steamClient {
    public static final String MOD_ID = E4steamConstants.MOD_ID;
    public static volatile SteamSession session;
    public static volatile SteamAccessMode selectedAccessMode = SteamAccessMode.FRIENDS_ONLY;
    /** Namespaced addon mode selected alongside {@link #selectedAccessMode}. */
    public static volatile String selectedCustomAccessMode = "";
    private static final Set<String> CONFIRMED_CUSTOM_ACCESS =
            Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
    public static final Logger LOGGER = LoggerFactory.getLogger(E4steamClient.MOD_ID);

    public static boolean customAccessConfirmed(String modeId) {
        return modeId != null && CONFIRMED_CUSTOM_ACCESS.contains(modeId);
    }

    public static void confirmCustomAccess(String modeId) {
        if (modeId != null && !modeId.isEmpty()) CONFIRMED_CUSTOM_ACCESS.add(modeId);
    }

    public static void init() {
        init(new RuntimeEnvironment("unknown", "unknown", "unknown", RuntimeMode.CLIENT, true),
                Collections.emptyList());
    }

    /** Initializes the stable addon platform from entry points already discovered by the loader. */
    public static void init(RuntimeEnvironment environment, List<AddonCandidate> addons) {
        // Overlay injection must happen before Minecraft creates its LWJGL
        // window. The call is a no-op outside the Unix overlay relaunch path.
        SteamRuntime.relaunchForOverlayIfNeeded();
        Config.INSTANCE.id(); // Touch to initialize for McQoy
        ModernLanSettings.initialize();
        SteamRuntime.get().enableModernVoiceProxy();
        SteamRuntime.get().minecraftSession(E4steamClient::hasMinecraftSession);
        SteamRuntime.preloadCompatibilityClasses();
        SteamClientApiAdapter.install();
        CoreApiPlatform.start(environment, addons);
        SteamRuntime.get().startAtGameLaunchAsync();
    }

    private static boolean hasMinecraftSession() {
        Object user=Minecraft.getInstance().getUser();
        for(String name:new String[]{"getAccessToken","method_1674","m_92547_","accessToken"})try {
            Object value=user.getClass().getMethod(name).invoke(user);
            if(value instanceof String)return ((String)value).length()>20 && !((String)value).matches("0+");
        } catch(ReflectiveOperationException absent){}
        return false;
    }

    public static void registerCommands(CommandDispatcher<CommandSourceStack> dispatcher) {
        if (Config.INSTANCE.restoreDedicatedCommands.value() && Agnos.isClient()) {
            BanListCommands.register(dispatcher);
            BanPlayerCommands.register(dispatcher);
            PardonCommand.register(dispatcher);

        }
        dispatcher.register(
                Commands.literal("e4steam")
                        .requires(CommandPermissionCompat.commandPredicate(src -> {
                            if (src.getServer() == null) {
                                return false;
                            }
                            if (src.getServer().isDedicatedServer()) {
                                return CommandPermissionCompat.hasPermission(src, 4);
                            } else {
                                try {
                                    return Mirror.isSingleplayerOwner(src.getServer(), src.getPlayerOrException());
                                } catch (CommandSyntaxException e) {
                                    return false;
                                }
                            }
                        }))
                        .then(Commands.literal("stop").executes(ctx -> {
                            var current = session;
                            if (current != null
                                    && current.state != SteamSession.State.STOPPED
                                    && current.state != SteamSession.State.STOPPING) {
                                showStopConfirmation(ctx.getSource(), current);
                            } else {
                                Mirror.sendFailureToSource(ctx.getSource(), Mirror.translatable("text.e4steam_minecraft.serverAlreadyClosed"));
                            }
                            return 1;
                        }))
                        .then(Commands.literal("start").executes(ctx -> {
                            var current = session;
                            if (current == null) {
                                Mirror.sendFailureToSource(
                                        ctx.getSource(),
                                        Mirror.translatable("text.e4steam_minecraft.serverAlreadyClosed")
                                );
                                return 0;
                            }
                            if (current.state != SteamSession.State.STOPPED
                                    && current.state != SteamSession.State.UNHEALTHY) {
                                Mirror.sendFailureToSource(
                                        ctx.getSource(),
                                        Mirror.translatable("text.e4steam_minecraft.serverAlreadyStarted")
                                );
                                return 0;
                            }

                            current.stop();
                            replaceAndStartSession(current);
                            Mirror.sendSuccessToSource(
                                    ctx.getSource(),
                                    Mirror.translatable("text.e4steam_minecraft.startSharing")
                            );
                            return 1;
                        }))
                        .then(Commands.literal("doctor").executes(ctx -> {
                            var thread = new Thread(() -> {
                                LOGGER.info("generating e4steam doctor report");
                                Mirror.sendSuccessToSource(ctx.getSource(), Mirror.translatable("text.e4steam_minecraft.doctor.start"));
                                var diag = Doctor.doctor();
                                LOGGER.info("e4steam doctor report:\n{}", diag);
                                Mirror.sendSuccessToSource(ctx.getSource(), Mirror.literal(Doctor.chatSummary()));
                            }, "e4steam-steam-doctor");
                            thread.setDaemon(true);
                            thread.start();
                            return 1;
                        }))
                        .then(Commands.literal("invite").executes(ctx -> {
                            var current = session;
                            if (current == null || current.state != SteamSession.State.STARTED) {
                                Mirror.sendFailureToSource(ctx.getSource(), Mirror.translatable("text.e4steam_minecraft.serverAlreadyClosed"));
                                return 0;
                            }

                            var source = ctx.getSource();
                            current.openInviteOverlayAsync().whenComplete((ignored, throwable) ->
                                    source.getServer().execute(() -> {
                                        if (throwable == null) {
                                            Mirror.sendSuccessToSource(source, Mirror.translatable("text.e4steam_minecraft.inviteFriends"));
                                        } else {
                                            Throwable cause = unwrapCompletionException(throwable);
                                            LOGGER.warn("Could not open the Steam invitation overlay", cause);
                                            Mirror.sendFailureToSource(
                                                    source,
                                                    Mirror.translatable("text.e4steam_minecraft.overlayUnavailable")
                                            );
                                        }
                                    })
                            );
                            return 1;
                        }))
                        .then(Commands.literal("restart").executes(ctx -> {
                            var current = session;
                            if (current != null) {
                                current.stop();
                                replaceAndStartSession(current);
                            } else {
                                Mirror.sendFailureToSource(ctx.getSource(), Mirror.translatable("text.e4steam_minecraft.serverAlreadyClosed"));
                            }
                            return 1;
                        }))
        );
    }

    private static void showStopConfirmation(CommandSourceStack source, SteamSession requestedSession) {
        Minecraft minecraft = Minecraft.getInstance();
        minecraft.execute(() -> {
            Screen previousScreen = MinecraftUiCompat.currentScreen(minecraft);
            MinecraftUiCompat.setScreen(minecraft, new ConfirmScreen(confirmed -> {
                MinecraftUiCompat.setScreen(minecraft, previousScreen);
                if (!confirmed) {
                    return;
                }

                source.getServer().execute(() -> {
                    if (session != requestedSession
                            || requestedSession.state == SteamSession.State.STOPPED
                            || requestedSession.state == SteamSession.State.STOPPING) {
                        Mirror.sendFailureToSource(
                                source,
                                Mirror.translatable("text.e4steam_minecraft.serverAlreadyClosed")
                        );
                        return;
                    }
                    requestedSession.stop();
                    Mirror.sendSuccessToSource(
                            source,
                            Mirror.translatable("text.e4steam_minecraft.closeServer")
                    );
                });
            },
                    Mirror.translatable("text.e4steam_minecraft.stopConfirmTitle"),
                    Mirror.translatable("text.e4steam_minecraft.stopConfirmMessage"),
                    Mirror.translatable("text.e4steam_minecraft.stopConfirmYes"),
                    Mirror.translatable("text.e4steam_minecraft.stopConfirmNo")));
        });
    }

    private static void replaceAndStartSession(SteamSession previous) {
        SteamSession replacement = new SteamSession(previous.localPort(), previous.accessMode(),
                previous.customAccessModeId());
        session = replacement;
        replacement.startAsync();
    }

    /** Stops active e4steam sharing before Minecraft connects to a regular server. */
    public static void stopSteamForDirectServerConnection() {
        SteamSession current = session;
        if (current != null) {
            current.stop();
            if (session == current) {
                session = null;
            }
        }
        SteamRuntime.get().stopForDirectServerConnection();
    }

    /** Called by the Steam callback thread after a validated lobby invitation was accepted. */
    public static void acceptSteamInvite(String endpoint, String hostName) {
        acceptSteamInvite(endpoint, hostName, true);
    }

    /** Called after a validated rich-presence address without a lobby join was accepted. */
    public static void acceptDirectSteamInvite(String endpoint, String hostName) {
        acceptSteamInvite(endpoint, hostName, false);
    }

    private static void acceptSteamInvite(String endpoint, String hostName, boolean lobbyBacked) {
        if (SteamAddress.tryParse(endpoint).isEmpty()
                && SteamDedicatedAddress.tryParse(endpoint).isEmpty()) {
            showSteamJoinFailure(Mirror.translatable("text.e4steam_minecraft.joinInvalidAddress"));
            return;
        }

        Minecraft minecraft = Minecraft.getInstance();
        minecraft.execute(() -> {
            String displayName = normalizedHostName(hostName);
            if (MinecraftUiCompat.currentScreen(minecraft) instanceof ConnectScreen) {
                if (lobbyBacked) {
                    SteamRuntime.get().cancelGuestJoin();
                }
                MinecraftUiCompat.addChatMessage(minecraft,
                        Mirror.translatable("text.e4steam_minecraft.joinAlreadyConnecting")
                );
                return;
            }
            if (minecraft.level == null) {
                Screen parent = currentOrMultiplayerScreen(minecraft);
                if (lobbyBacked) {
                    claimSteamInviteAndConnect(minecraft, endpoint, displayName, parent, null, false);
                } else {
                    SteamRuntime.get().cancelGuestJoin();
                    connectToSteamHost(minecraft, endpoint, displayName, parent);
                }
                return;
            }

            Screen previousScreen = MinecraftUiCompat.currentScreen(minecraft);
            Component title = Mirror.translatable("text.e4steam_minecraft.joinInviteTitle");
            Component message = Mirror.translatable("text.e4steam_minecraft.joinInviteMessage", displayName);
            MinecraftUiCompat.setScreen(minecraft, new ConfirmScreen(confirmed -> {
                if (!confirmed) {
                    if (lobbyBacked) {
                        SteamRuntime.get().cancelGuestJoin();
                    }
                    MinecraftUiCompat.setScreen(minecraft, previousScreen);
                    return;
                }

                Screen returnScreen = multiplayerScreen();
                MinecraftUiCompat.setScreen(minecraft, MinecraftUiCompat.messageScreen(
                        Mirror.translatable("connect.connecting"),
                        previousScreen
                ));
                if (lobbyBacked) {
                    claimSteamInviteAndConnect(
                            minecraft,
                            endpoint,
                            displayName,
                            returnScreen,
                            previousScreen,
                            true
                    );
                } else {
                    SteamRuntime.get().cancelGuestJoin();
                    disconnectAndConnectDirectInvite(
                            minecraft,
                            endpoint,
                            displayName,
                            returnScreen,
                            previousScreen
                    );
                }
            }, title, message,
                    Mirror.translatable("text.e4steam_minecraft.joinInviteConfirm"),
                    Mirror.translatable("text.e4steam_minecraft.joinInviteStay")));
        });
    }

    private static void disconnectAndConnectDirectInvite(
            Minecraft minecraft,
            String endpoint,
            String hostName,
            Screen parent,
            Screen rejectionScreen
    ) {
        try {
            MinecraftUiCompat.disconnect(minecraft, parent);
            connectToSteamHost(minecraft, endpoint, hostName, parent);
        } catch (ReflectiveOperationException exception) {
            LOGGER.warn("Could not leave the current world for a Steam invitation", exception);
            MinecraftUiCompat.setScreen(minecraft, rejectionScreen);
            showSteamJoinFailure(exception.getMessage());
        }
    }

    /** Displays an invitation/join error without touching Minecraft UI from a Steam callback thread. */
    public static void showSteamJoinFailure(String detail) {
        Component reason = Mirror.translatable("text.e4steam_minecraft.connectionError");
        if (detail != null && !detail.isBlank()) {
            reason = Mirror.append(reason, Mirror.literal(": " + detail));
        }
        showSteamJoinFailure(reason);
    }

    public static boolean tracksMinecraftLogin() { return true; }

    /** Ends an expired Minecraft login instead of leaving the connection screen spinning. */
    public static void showSteamJoinTimeout(Component reason) {
        Minecraft minecraft = Minecraft.getInstance();
        Screen expiredScreen = MinecraftUiCompat.currentScreen(minecraft);
        minecraft.execute(() -> {
            if (MinecraftUiCompat.currentScreen(minecraft) != expiredScreen) return;
            if (minecraft.level == null && MinecraftUiCompat.currentScreen(minecraft) instanceof ConnectScreen) {
                SteamRuntime.get().cancelClientConnection();
                MinecraftUiCompat.setScreen(minecraft, new DisconnectedScreen(
                        multiplayerScreen(), Mirror.translatable("connect.failed"), reason));
            } else {
                showSteamJoinFailure(reason);
            }
        });
    }

    /** Displays a localized invitation/join error on the Minecraft thread. */
    public static void showSteamJoinFailure(Component reason) {
        Minecraft minecraft = Minecraft.getInstance();
        minecraft.execute(() -> {
            if (minecraft.level != null || MinecraftUiCompat.currentScreen(minecraft) instanceof ConnectScreen) {
                MinecraftUiCompat.addChatMessage(minecraft, reason);
                return;
            }

            Screen parent = currentOrMultiplayerScreen(minecraft);
            MinecraftUiCompat.setScreen(minecraft, new DisconnectedScreen(
                    parent,
                    Mirror.translatable("connect.failed"),
                    reason
            ));
        });
    }

    private static void connectToSteamHost(
            Minecraft minecraft,
            String endpoint,
            String hostName,
            Screen parent
    ) {
        try {
            MinecraftUiCompat.connect(
                    parent,
                    minecraft,
                    ServerAddress.parseString(endpoint),
                    hostName,
                    link.e4steam.steam.SteamNamedAddress.displayFor(endpoint)
            );
        } catch (Throwable throwable) {
            LOGGER.error("Could not begin connecting to a Steam invitation", throwable);
            SteamRuntime.get().cancelGuestJoin();
            showSteamJoinFailure(throwable.getMessage());
        }
    }

    private static void claimSteamInviteAndConnect(
            Minecraft minecraft,
            String endpoint,
            String hostName,
            Screen parent,
            Screen rejectionScreen,
            boolean disconnectCurrent
    ) {
        var claim = disconnectCurrent
                ? SteamRuntime.get().claimGuestInvite(endpoint)
                : SteamRuntime.get().beginGuestConnect(endpoint);
        claim.whenComplete((claimed, throwable) ->
                minecraft.execute(() -> {
                    if (throwable != null || !Boolean.TRUE.equals(claimed)) {
                        rejectSteamInvite(minecraft, rejectionScreen, throwable);
                        return;
                    }

                    if (disconnectCurrent && minecraft.level != null) {
                        try {
                            MinecraftUiCompat.disconnect(minecraft, parent);
                        } catch (ReflectiveOperationException disconnectFailure) {
                            rejectSteamInvite(minecraft, rejectionScreen, disconnectFailure);
                            return;
                        }
                    }
                    if (!disconnectCurrent) {
                        connectToSteamHost(minecraft, endpoint, hostName, parent);
                        return;
                    }

                    // Integrated-server shutdown can block while the world is
                    // saved. Start the Minecraft connection timeout only after
                    // that completes, and revalidate that the lobby survived.
                    SteamRuntime.get().beginGuestConnect(endpoint).whenComplete((armed, armFailure) ->
                            minecraft.execute(() -> {
                                if (armFailure != null || !Boolean.TRUE.equals(armed)) {
                                    rejectSteamInvite(minecraft, null, armFailure);
                                    return;
                                }
                                connectToSteamHost(minecraft, endpoint, hostName, parent);
                            })
                    );
                })
        );
    }

    private static void rejectSteamInvite(Minecraft minecraft, Screen rejectionScreen, Throwable throwable) {
        if (throwable != null) {
            LOGGER.warn("Could not claim the Steam invitation", unwrapCompletionException(throwable));
        }
        if (minecraft.level != null) {
            MinecraftUiCompat.setScreen(minecraft, rejectionScreen);
        }
        showSteamJoinFailure(Mirror.translatable("text.e4steam_minecraft.joinExpired"));
    }

    private static Screen currentOrMultiplayerScreen(Minecraft minecraft) {
        Screen current = MinecraftUiCompat.currentScreen(minecraft);
        return current != null ? current : multiplayerScreen();
    }

    private static Screen multiplayerScreen() {
        return new JoinMultiplayerScreen(new TitleScreen());
    }

    private static String normalizedHostName(String hostName) {
        if (hostName == null || hostName.isBlank()) {
            return Mirror.translatable("text.e4steam_minecraft.steamFriend").getString();
        }
        String normalized = hostName.replaceAll("[\\p{Cc}\\p{Cf}]", "").strip();
        if (normalized.isEmpty()) {
            return Mirror.translatable("text.e4steam_minecraft.steamFriend").getString();
        }
        return normalized.length() <= 64 ? normalized : normalized.substring(0, 64);
    }

    private static Throwable unwrapCompletionException(Throwable throwable) {
        Throwable current = throwable;
        while (current instanceof CompletionException && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }
}
