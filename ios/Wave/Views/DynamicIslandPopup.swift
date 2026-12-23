import WaveCore
import SwiftUI

/**
 * Automatic in-app Dynamic Island music pop-up anchored at the top cutout/island zone.
 * Pops in smoothly whenever music plays or switches tracks, expands on tap into full playback
 * and seek controls, and stays synced with Apple's system Now Playing Dynamic Island.
 */
struct DynamicIslandPopup: View {
    @EnvironmentObject private var player: Player
    @EnvironmentObject private var clock: PlaybackClock
    @EnvironmentObject private var library: Library

    let hidden: Bool
    let onOpenPlayer: () -> Void

    @State private var expanded = false
    @State private var dismissedId: String?
    @State private var popping = false
    @State private var popTask: Task<Void, Never>?
    @State private var dragging = false
    @State private var dragFrac: Double = 0

    var body: some View {
        GeometryReader { geo in
            let safeTop = geo.safeAreaInsets.top
            // Align snugly inside the Dynamic Island band on Face ID / Island iPhones, or cleanly under the bar on older screens.
            let topPad: CGFloat = expanded
                ? max(12, safeTop > 48 ? safeTop - 40 : safeTop + 6)
                : (safeTop >= 52 ? 11 : max(8, safeTop + 4))

            if let song = player.current, !hidden, dismissedId != song.videoId {
                VStack {
                    capsuleView(for: song)
                        .padding(.top, topPad)
                        .padding(.horizontal, 12)
                    Spacer(minLength: 0)
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
                .ignoresSafeArea(edges: .top)
                .transition(.move(edge: .top).combined(with: .scale(scale: 0.86, anchor: .top)).combined(with: .opacity))
            }
        }
        .onChange(of: player.current?.videoId) { id in
            guard let id else {
                expanded = false
                dismissedId = nil
                popping = false
                popTask?.cancel()
                return
            }
            dismissedId = nil
            triggerPop()
        }
        .onChange(of: player.isPlaying) { playing in
            if playing, player.current != nil {
                triggerPop()
            }
        }
    }

    private func triggerPop() {
        popTask?.cancel()
        withAnimation(.spring(response: 0.36, dampingFraction: 0.78)) {
            popping = true
        }
        popTask = Task {
            try? await Task.sleep(nanoseconds: 3_000_000_000)
            guard !Task.isCancelled else { return }
            await MainActor.run {
                withAnimation(.spring(response: 0.4, dampingFraction: 0.84)) {
                    popping = false
                }
            }
        }
    }

    @ViewBuilder
    private func capsuleView(for song: Song) -> some View {
        let shape = RoundedRectangle(cornerRadius: expanded ? 30 : 22, style: .continuous)
        let liked = library.isLiked(song)
        let dur = player.duration

        Group {
            if !expanded {
                HStack(spacing: 9) {
                    Artwork(url: song.thumbnailUrl, size: Art.row, corner: 7)
                        .frame(width: 24, height: 24)
                    VStack(alignment: .leading, spacing: 0.5) {
                        Text(song.title)
                            .font(.system(size: 12.5, weight: .semibold))
                            .foregroundStyle(.white)
                            .lineLimit(1)
                        if popping && !song.artist.isEmpty {
                            Text(song.artist)
                                .font(.system(size: 10.5))
                                .foregroundStyle(.white.opacity(0.68))
                                .lineLimit(1)
                                .transition(.opacity)
                        }
                    }
                    IslandBars(active: player.isPlaying)
                    Button {
                        player.toggle()
                    } label: {
                        Image(systemName: player.isPlaying ? "pause.fill" : "play.fill")
                            .font(.system(size: 12.5, weight: .bold))
                            .foregroundStyle(.white)
                            .frame(width: 26, height: 26)
                            .contentShape(Circle())
                    }
                    .buttonStyle(.plain)
                }
                .padding(.horizontal, 10)
                .padding(.vertical, popping ? 7 : 6)
                .frame(minWidth: popping ? 216 : 190, maxWidth: popping ? 276 : 244)
                .contentShape(Capsule())
                .onTapGesture {
                    withAnimation(.spring(response: 0.36, dampingFraction: 0.8)) {
                        expanded = true
                        popping = false
                    }
                }
            } else {
                VStack(spacing: 10) {
                    HStack(spacing: 11) {
                        Artwork(url: song.thumbnailUrl, size: Art.row, corner: 11)
                            .frame(width: 44, height: 44)
                            .onTapGesture {
                                expanded = false
                                onOpenPlayer()
                            }
                        VStack(alignment: .leading, spacing: 2) {
                            Text(song.title)
                                .font(.system(size: 14, weight: .semibold))
                                .foregroundStyle(.white)
                                .lineLimit(1)
                            Text(song.artist.isEmpty ? "Unknown artist" : song.artist)
                                .font(.system(size: 12))
                                .foregroundStyle(.white.opacity(0.7))
                                .lineLimit(1)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .contentShape(Rectangle())
                        .onTapGesture {
                            expanded = false
                            onOpenPlayer()
                        }
                        Button {
                            library.toggleLike(song)
                        } label: {
                            Image(systemName: liked ? "heart.fill" : "heart")
                                .font(.system(size: 17))
                                .foregroundStyle(liked ? Theme.accent : .white)
                                .frame(width: 32, height: 32)
                        }
                        .buttonStyle(.plain)
                        Button {
                            withAnimation(.spring(response: 0.34, dampingFraction: 0.84)) {
                                expanded = false
                            }
                        } label: {
                            Image(systemName: "chevron.up")
                                .font(.system(size: 14, weight: .semibold))
                                .foregroundStyle(.white.opacity(0.8))
                                .frame(width: 30, height: 30)
                        }
                        .buttonStyle(.plain)
                    }

                    if dur > 0 {
                        let shown = dragging ? dragFrac : min(max(clock.position / dur, 0), 1)
                        VStack(spacing: 3) {
                            GeometryReader { g in
                                ZStack(alignment: .leading) {
                                    Capsule().fill(.white.opacity(0.22)).frame(height: 4)
                                    Capsule().fill(.white).frame(width: g.size.width * shown, height: 4)
                                }
                                .frame(height: 18)
                                .contentShape(Rectangle())
                                .gesture(
                                    DragGesture(minimumDistance: 0)
                                        .onChanged { v in
                                            dragging = true
                                            dragFrac = min(max(v.location.x / max(g.size.width, 1), 0), 1)
                                        }
                                        .onEnded { v in
                                            let f = min(max(v.location.x / max(g.size.width, 1), 0), 1)
                                            dragging = false
                                            player.seek(to: dur * f)
                                        }
                                )
                            }
                            .frame(height: 18)
                            HStack {
                                Text(formatTime(dragging ? dur * dragFrac : clock.position))
                                Spacer()
                                Text(formatTime(dur))
                            }
                            .font(.system(size: 10.5, design: .monospaced))
                            .foregroundStyle(.white.opacity(0.6))
                        }
                    }

                    HStack(spacing: 22) {
                        Button {
                            expanded = false
                            onOpenPlayer()
                        } label: {
                            Image(systemName: "arrow.up.left.and.arrow.down.right")
                                .font(.system(size: 15, weight: .medium))
                                .foregroundStyle(.white.opacity(0.8))
                                .frame(width: 34, height: 34)
                        }
                        .buttonStyle(.plain)

                        Button { player.previous() } label: {
                            Image(systemName: "backward.fill")
                                .font(.system(size: 20))
                                .foregroundStyle(.white)
                                .frame(width: 36, height: 36)
                        }
                        .buttonStyle(.plain)

                        Button { player.toggle() } label: {
                            Image(systemName: player.isPlaying ? "pause.fill" : "play.fill")
                                .font(.system(size: 20))
                                .foregroundStyle(Color(red: 0.04, green: 0.05, blue: 0.06))
                                .frame(width: 44, height: 44)
                                .background(Circle().fill(.white))
                        }
                        .buttonStyle(.plain)

                        Button { player.next() } label: {
                            Image(systemName: "forward.fill")
                                .font(.system(size: 20))
                                .foregroundStyle(.white)
                                .frame(width: 36, height: 36)
                        }
                        .buttonStyle(.plain)

                        Button {
                            withAnimation(.spring(response: 0.3, dampingFraction: 0.85)) {
                                expanded = false
                                dismissedId = song.videoId
                            }
                        } label: {
                            Image(systemName: "xmark")
                                .font(.system(size: 14, weight: .semibold))
                                .foregroundStyle(.white.opacity(0.75))
                                .frame(width: 34, height: 34)
                        }
                        .buttonStyle(.plain)
                    }
                }
                .padding(.horizontal, 16)
                .padding(.vertical, 14)
                .frame(maxWidth: 360)
            }
        }
        .background(Color(red: 0.043, green: 0.047, blue: 0.063).opacity(0.96), in: shape)
        .overlay(shape.stroke(.white.opacity(0.16), lineWidth: 0.8))
        .shadow(color: .black.opacity(0.35), radius: 14, y: 6)
        .gesture(
            DragGesture(minimumDistance: 16)
                .onEnded { v in
                    if v.translation.height < -32 {
                        withAnimation(.spring(response: 0.32, dampingFraction: 0.85)) {
                            if expanded { expanded = false } else { dismissedId = song.videoId }
                        }
                    } else if v.translation.height > 28, !expanded {
                        withAnimation(.spring(response: 0.36, dampingFraction: 0.8)) {
                            expanded = true
                            popping = false
                        }
                    }
                }
        )
    }

    private func formatTime(_ seconds: Double) -> String {
        let total = max(0, Int(seconds))
        return String(format: "%d:%02d", total / 60, total % 60)
    }
}

private struct IslandBars: View {
    let active: Bool

    var body: some View {
        TimelineView(.animation(minimumInterval: 0.14, paused: !active)) { ctx in
            let t = ctx.date.timeIntervalSinceReferenceDate
            HStack(spacing: 2) {
                ForEach(0..<3, id: \.self) { i in
                    let h: CGFloat = active
                        ? 4 + 8 * CGFloat(0.5 + 0.5 * sin(t * 7.5 + Double(i) * 1.6))
                        : 4
                    Capsule()
                        .fill(Theme.accent)
                        .frame(width: 2.2, height: h)
                }
            }
            .frame(width: 12, height: 14)
        }
    }
}
