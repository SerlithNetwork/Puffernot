package gg.pufferfish.pufferfish;

import com.destroystokyo.paper.VersionHistoryManager;
import com.destroystokyo.paper.util.VersionFetcher;
import com.google.gson.JsonElement;
import com.google.gson.JsonIOException;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import io.papermc.paper.ServerBuildInfo;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.concurrent.TimeUnit;

import static io.papermc.paper.ServerBuildInfo.StringRepresentation.VERSION_SIMPLE;
import static net.minecraft.server.MinecraftServer.COMPONENT_LOGGER;

@NullMarked
public class PufferfishVersionFetcher implements VersionFetcher {

    private static final Logger LOGGER = LoggerFactory.getLogger(PufferfishVersionFetcher.class.getSimpleName());
    private static final long CACHE_TIME = TimeUnit.MINUTES.toMillis(30);

    private static final String REPOSITORY = "SerlithNetwork/Puffernot";
    private static final String DOWNLOAD_PAGE = "https://github.com/SerlithNetwork/Puffernot/releases";
    private static final String API = "https://yoimiya.serlith.net/v1/projects/pufferfish";
    private static final TextColor COLOR_SECONDARY = TextColor.color(0x87, 0xDD, 0xFF);

    private static final int DISTANCE_ERROR = -1;
    private static final int DISTANCE_UNKNOWN = -2;
    private static final int DISTANCE_SERVICE_DOWN = -3;
    private static final int STATUS_FAILED = -1;
    private static final int TIMEOUT_MILLIS = 5000;
    private static final ServerBuildInfo BUILD_INFO = ServerBuildInfo.buildInfo();
    private static final String USER_AGENT = BUILD_INFO.brandName() + "/" + BUILD_INFO.asString(VERSION_SIMPLE) + " (https://serlith.net)";

    private record Response(int status, @Nullable JsonElement body, @Nullable String failure) {
        boolean notFound() {
            return this.status == HttpURLConnection.HTTP_NOT_FOUND;
        }

        boolean failed() {
            return this.failure != null;
        }
    }

    private static final class Reporter {

        private boolean warned;

        void warnUnavailable(final String service, final Response response) {
            if (!this.warned) {
                this.warned = true;
                LOGGER.warn("Could not check for updates, {} is unavailable: {}", service, response.failure() != null ? response.failure() : "HTTP " + response.status());
            }
        }

        void warnUnexpected(final String service, final RuntimeException ex) {
            if (!this.warned) {
                this.warned = true;
                LOGGER.warn("Could not check for updates, unexpected response from {}: {}", service, PufferfishVersionFetcher.oneLine(ex.toString()));
            }
        }
    }

    private record MinecraftVersionFetcher(String latestVersion, int distance) {
    }

    @Override
    public long getCacheTime() {
        return CACHE_TIME;
    }

    @Override
    public Component getVersionMessage() {
        try {
            final Component updateMessage;
            final ServerBuildInfo build = ServerBuildInfo.buildInfo();
            if (build.buildNumber().isEmpty() && build.gitCommit().isEmpty()) {
                updateMessage = Component.text("You are running a development version without access to version information", TextColor.color(0xFF5300));
            } else {
                updateMessage = PufferfishVersionFetcher.statusMessage(PufferfishVersionFetcher.fetchDistance(new Reporter()));
            }
            final Component history = this.getHistory();

            return history != null ? Component.textOfChildren(updateMessage, Component.newline(), history) : updateMessage;
        } catch (final RuntimeException ex) {
            LOGGER.warn("Unexpected error while building the version message: {}", PufferfishVersionFetcher.oneLine(ex.toString()));
            return PufferfishVersionFetcher.statusMessage(DISTANCE_ERROR);
        }
    }

    public static void getUpdateStatusStartupMessage() {
        try {
            PufferfishVersionFetcher.logStartupMessage();
        } catch (final RuntimeException ex) {
            LOGGER.warn("Unexpected error while checking for updates: {}", PufferfishVersionFetcher.oneLine(ex.toString()));
            COMPONENT_LOGGER.error(Component.text("*** Error obtaining version information! Cannot fetch version info ***"));
        }
    }

    private static void logStartupMessage() {
        final OptionalInt buildNumber = BUILD_INFO.buildNumber();
        if (buildNumber.isEmpty() && BUILD_INFO.gitCommit().isEmpty()) {
            COMPONENT_LOGGER.warn(Component.text("*** You are running a development version without access to version information ***"));
            return;
        }

        final Reporter reporter = new Reporter();
        final Optional<MinecraftVersionFetcher> apiResult = PufferfishVersionFetcher.fetchMinecraftVersionList(BUILD_INFO.minecraftVersionId(), reporter);
        final int distance = PufferfishVersionFetcher.fetchDistance(reporter);

        switch (distance) {
            case DISTANCE_ERROR -> COMPONENT_LOGGER.error(Component.text("*** Error obtaining version information! Cannot fetch version info ***"));
            case 0 -> apiResult.ifPresent(result -> {
                COMPONENT_LOGGER.warn(Component.text("*************************************************************************************"));
                COMPONENT_LOGGER.warn(Component.text("You are running the latest build for your Minecraft version (" + BUILD_INFO.minecraftVersionId() + ")"));
                COMPONENT_LOGGER.warn(Component.text("However, you are " + result.distance() + " release(s) behind the latest stable release (" + result.latestVersion() + ")!"));
                COMPONENT_LOGGER.warn(Component.text("It is recommended that you update as soon as possible"));
                COMPONENT_LOGGER.warn(Component.text(DOWNLOAD_PAGE));
                COMPONENT_LOGGER.warn(Component.text("*************************************************************************************"));
            });
            case DISTANCE_UNKNOWN -> COMPONENT_LOGGER.warn(Component.text("*** You are running an unknown version! Cannot fetch version info ***"));
            case DISTANCE_SERVICE_DOWN -> COMPONENT_LOGGER.warn(Component.text("*** Could not check for updates, the version service is unavailable ***"));
            default -> {
                if (apiResult.isPresent()) {
                    COMPONENT_LOGGER.warn(Component.text("*** You are running an outdated version of Minecraft, which is " + apiResult.get().distance() + " release(s) and " + distance + " build(s) behind!"));
                    COMPONENT_LOGGER.warn(Component.text("*** Please update to the latest stable version on " + DOWNLOAD_PAGE + " ***"));
                } else {
                    COMPONENT_LOGGER.info(Component.text("*** Currently you are " + distance + " build(s) behind ***"));
                    COMPONENT_LOGGER.info(Component.text("*** It is highly recommended to download the latest build from " + DOWNLOAD_PAGE + " ***"));
                }
            }
        }
    }

    private static Component statusMessage(final int distance) {
        return switch (distance) {
            case DISTANCE_ERROR -> Component.text(" ❌ ", NamedTextColor.DARK_RED)
                .append(Component.text("Error obtaining version information", NamedTextColor.RED));
            case 0 -> Component.text(" ✔ ", NamedTextColor.DARK_GREEN)
                .append(Component.text("You are running the latest version", COLOR_SECONDARY));
            case DISTANCE_UNKNOWN -> Component.text(" ❓ ", NamedTextColor.DARK_GRAY)
                .append(Component.text("Unknown version", COLOR_SECONDARY));
            case DISTANCE_SERVICE_DOWN -> Component.text(" ❌ ", NamedTextColor.DARK_RED)
                .append(Component.text("Service unavailable, try again later", NamedTextColor.RED));
            default -> Component.text(" ■ ", NamedTextColor.GRAY)
                .append(Component.textOfChildren(
                    Component.text("You are ", COLOR_SECONDARY),
                    Component.text(distance, NamedTextColor.WHITE),
                    Component.text(" version(s) behind. ", COLOR_SECONDARY),
                    Component.text("Click here to update", NamedTextColor.WHITE, TextDecoration.UNDERLINED)
                        .hoverEvent(Component.text("Click to open", NamedTextColor.WHITE))
                        .clickEvent(ClickEvent.openUrl(DOWNLOAD_PAGE))
                ));
        };
    }

    private static int fetchDistance(final Reporter reporter) {
        final OptionalInt buildNumber = BUILD_INFO.buildNumber();
        if (buildNumber.isPresent()) {
            return PufferfishVersionFetcher.fetchDistanceFromSiteApi(BUILD_INFO.minecraftVersionId(), buildNumber.getAsInt(), reporter);
        }

        final Optional<String> gitBranch = BUILD_INFO.gitBranch();
        final Optional<String> gitCommit = BUILD_INFO.gitCommit();
        if (gitBranch.isPresent() && gitCommit.isPresent()) {
            return PufferfishVersionFetcher.fetchDistanceFromGitHub(gitBranch.get(), gitCommit.get(), reporter);
        }
        return DISTANCE_ERROR;
    }

    private static int fetchDistanceFromSiteApi(final String minecraftVersion, final int currentBuild, final Reporter reporter) {
        final Response response = PufferfishVersionFetcher.get(API + "/versions/" + minecraftVersion + "/builds/latest");
        if (response.notFound()) {
            return DISTANCE_UNKNOWN;
        }
        if (response.failed() || response.body() == null) {
            reporter.warnUnavailable("Yoimiya", response);
            return DISTANCE_SERVICE_DOWN;
        }

        try {
            final int latest = response.body().getAsJsonObject().get("id").getAsInt();
            return Math.max(latest - currentBuild, 0);
        } catch (final RuntimeException ex) {
            reporter.warnUnexpected("Yoimiya", ex);
            return DISTANCE_ERROR;
        }
    }

    private static Optional<MinecraftVersionFetcher> fetchMinecraftVersionList(final String currentVersion, final Reporter reporter) {
        try {
            final Response response = PufferfishVersionFetcher.get(API);
            if (response.failed() || response.body() == null) {
                reporter.warnUnavailable("Yoimiya", response);
                return Optional.empty();
            }

            final JsonObject versions = response.body().getAsJsonObject().getAsJsonObject("versions");
            final List<String> versionList = new ArrayList<>();
            for (final String family : versions.keySet()) {
                for (final JsonElement version : versions.getAsJsonArray(family)) {
                    versionList.add(version.getAsString());
                }
            }

            for (final String latestVersion : versionList) {
                if (latestVersion.equals(currentVersion)) {
                    return Optional.empty();
                }

                final Response build = PufferfishVersionFetcher.get(API + "/versions/" + latestVersion + "/builds/latest");
                if (build.notFound()) {
                    continue;
                }
                if (build.failed() || build.body() == null) {
                    reporter.warnUnavailable("Yoimiya", build);
                    return Optional.empty();
                }

                if (PufferfishVersionFetcher.isStable(build.body().getAsJsonObject().get("channel").getAsString())) {
                    final int distance = versionList.indexOf(currentVersion) - versionList.indexOf(latestVersion);
                    if (distance < 0) {
                        return Optional.empty();
                    }

                    return Optional.of(new MinecraftVersionFetcher(latestVersion, distance));
                }
            }
        } catch (final RuntimeException ex) {
            reporter.warnUnexpected("Yoimiya", ex);
        }
        return Optional.empty();
    }

    private static boolean isStable(final String channel) {
        return "STABLE".equals(channel) || "RECOMMENDED".equals(channel);
    }

    // Contributed by Techcable <Techcable@outlook.com> in GH-65
    private static int fetchDistanceFromGitHub(final String branch, final String hash, final Reporter reporter) {
        final Response response = PufferfishVersionFetcher.get("https://api.github.com/repos/%s/compare/%s...%s".formatted(REPOSITORY, branch, hash));
        if (response.notFound()) {
            return DISTANCE_UNKNOWN; // Unknown commit
        }
        if (response.failed() || response.body() == null) {
            reporter.warnUnavailable("GitHub", response);
            return DISTANCE_SERVICE_DOWN;
        }

        try {
            final JsonObject obj = response.body().getAsJsonObject();
            final String status = obj.get("status").getAsString();
            return switch (status) {
                case "identical" -> 0;
                case "behind" -> obj.get("behind_by").getAsInt();
                default -> DISTANCE_ERROR;
            };
        } catch (final RuntimeException ex) {
            reporter.warnUnexpected("GitHub", ex);
            return DISTANCE_ERROR;
        }
    }

    private static Response get(final String url) {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) URI.create(url).toURL().openConnection();
            connection.setConnectTimeout(TIMEOUT_MILLIS);
            connection.setReadTimeout(TIMEOUT_MILLIS);
            connection.setRequestProperty("User-Agent", USER_AGENT);
            connection.setRequestProperty("Accept", "application/json");

            final int status = connection.getResponseCode();
            if (status == HttpURLConnection.HTTP_NOT_FOUND) {
                LOGGER.debug("HTTP 404 from {}", url);
                return new Response(status, null, null);
            }
            if (status / 100 != 2) {
                return new Response(status, null, PufferfishVersionFetcher.describeFailure(connection, status));
            }

            try (final BufferedReader reader = new BufferedReader(new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8))) {
                return new Response(status, JsonParser.parseReader(reader), null);
            } catch (final JsonParseException ex) {
                if (ex instanceof JsonIOException && ex.getCause() instanceof final IOException io) {
                    throw io;
                }
                return new Response(status, null, "invalid response (not JSON)");
            }
        } catch (final SocketTimeoutException ex) {
            return new Response(STATUS_FAILED, null, "timed out");
        } catch (final IOException | RuntimeException ex) {
            return new Response(STATUS_FAILED, null, "connection failed (" + PufferfishVersionFetcher.oneLine(ex.toString()) + ")");
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    private static String oneLine(final String text) {
        int end = 0;
        while (end < text.length() && text.charAt(end) != '\r' && text.charAt(end) != '\n') {
            end++;
        }
        return text.substring(0, Math.min(end, 200));
    }

    private static String describeFailure(final HttpURLConnection connection, final int status) {
        final boolean rateLimited = status == 429
            || status == HttpURLConnection.HTTP_FORBIDDEN
            && (connection.getHeaderField("Retry-After") != null || "0".equals(connection.getHeaderField("X-RateLimit-Remaining")));
        return rateLimited ? "rate limited (HTTP " + status + ")" : "HTTP " + status;
    }

    private @Nullable Component getHistory() {
        final VersionHistoryManager.VersionData data = VersionHistoryManager.INSTANCE.getVersionData();
        if (data == null) {
            return null;
        }

        final String oldVersion = data.getOldVersion();
        if (oldVersion == null) {
            return null;
        }

        return Component.text(" ■ ", NamedTextColor.GRAY)
            .append(Component.text("Previous version: ", COLOR_SECONDARY))
            .append(Component.text(oldVersion, NamedTextColor.GRAY, TextDecoration.ITALIC));
    }

}
