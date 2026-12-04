package dev.gaboron.echo;

import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint;
import org.pf4j.Extension;
import java.util.List;

@Extension
public final class EchoExtension implements PlaybackExtensionPoint {
    @Override public void onStateChanged(State state) {
        var runtime = EchoPlugin.active;
        if (runtime != null) runtime.onState(state.name());
    }

    @Override public void onIsPlayingChanged(boolean playing) {
        var runtime = EchoPlugin.active;
        if (runtime != null) runtime.onPlaying(playing);
    }

    @Override public void onSeekTo(long position) {
        var runtime = EchoPlugin.active;
        if (runtime != null) runtime.offer((recorder, time) -> recorder.seek(time, position));
    }

    @Override public void onPositionUpdated(long position) {
        var runtime = EchoPlugin.active;
        if (runtime != null) runtime.offer((recorder, time) -> recorder.position(time, position));
    }

    @Override public String onBeforeLoadLyrics(MediaItem item) {
        var runtime = EchoPlugin.active;
        if (runtime != null) runtime.onMedia(() -> EchoPlugin.track(item, true));
        return null;
    }

    @Override public String onAfterLoadLyrics(MediaItem item) {
        var runtime = EchoPlugin.active;
        if (runtime != null) runtime.offer((recorder, time) -> recorder.lyricsFallback(time, EchoPlugin.track(item, true)));
        return null;
    }

    @Override public void onLyricsLinesUpdated(List<LyricsLine> lines) {
        var runtime = EchoPlugin.active;
        if (runtime != null) runtime.offer((recorder, time) -> recorder.lyrics(time, lines.size(),
                lines.stream().anyMatch(line -> !line.getLyricsCells().isEmpty()),
                lines.stream().anyMatch(line -> line.getPureSubText() != null && !line.getPureSubText().isBlank())));
    }
}
