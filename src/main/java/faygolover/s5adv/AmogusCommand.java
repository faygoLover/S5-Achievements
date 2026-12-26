package faygolover.s5adv;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.level.block.state.properties.NoteBlockInstrument;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;

/**
 * Пасхалка {@code /amogus}, без прав: картинка в чат и мелодия нотных блоков только этому игроку, первый раз — скрытое
 * достижение {@code s5:amogus}. Пока идёт пауза {@link #COOLDOWN}, повторный ввод молчит.
 */
public final class AmogusCommand {
    private AmogusCommand() {}

    private static final int COOLDOWN = 100;

    /** 10 строк — столько видно при закрытом чате. Буква — цвет {@code █}, точка — пусто. */
    private static final String[] ART = {
            "...RRRRRR..",
            "..RRRRRRRR.",
            "..RRRWWCCCC",
            "DDRRRCCCCCC",
            "DDRRRBBBBBB",
            "DDRRRRRRRR.",
            "DDRRRRRRRR.",
            "DDRRRRRRRR.",
            "..RRR..RRR.",
            "..DDD..DDD."};
    private static final Component PICTURE = picture();

    private record Note(int tick, NoteBlockInstrument instrument, int note, float volume) {}

    /** Тик от начала, инструмент, нота нотного блока 0–24, громкость. */
    private static final Note[] SONG = {
            bit(0, 18), bit(6, 21), bit(12, 23), bit(18, 24), bit(24, 23), bit(30, 21), bit(36, 18),
            bit(48, 16), bit(51, 20), bit(54, 18),
            bass(0, 6), bass(12, 6), bass(24, 6), bass(36, 6), bass(54, 6), bass(63, 1), bass(66, 6),
            drum(0), drum(18), drum(24), drum(36), drum(54), drum(66),
            snare(12), snare(36), snare(60),
            hat(0), hat(6), hat(12), hat(18), hat(24), hat(30), hat(36), hat(42), hat(48), hat(54)};

    /** Кому играет (или идёт пауза) → тик сервера, на котором ввели команду. */
    private static final Map<UUID, Integer> STARTED = new HashMap<>();

    public static void register(CommandDispatcher<CommandSourceStack> d) {
        d.register(Commands.literal("amogus").executes(c -> run(c.getSource())));
    }

    private static int run(CommandSourceStack source) throws CommandSyntaxException {
        ServerPlayer p = source.getPlayerOrException();
        if (STARTED.putIfAbsent(p.getUUID(), p.server.getTickCount()) != null) return 0;
        p.sendSystemMessage(PICTURE);
        S5Advancements.grant(p, "amogus");
        return 1;
    }

    static void onTick(TickEvent.ServerTickEvent e) {
        if (e.phase != TickEvent.Phase.END || STARTED.isEmpty()) return;
        MinecraftServer server = e.getServer();
        for (Iterator<Map.Entry<UUID, Integer>> it = STARTED.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<UUID, Integer> entry = it.next();
            // команда может прийти и до, и после этого тика: со следующего номера первая нота не потеряется
            int tick = server.getTickCount() - entry.getValue() - 1;
            if (tick >= COOLDOWN) {
                it.remove();
                continue;
            }
            ServerPlayer p = server.getPlayerList().getPlayer(entry.getKey());
            if (p == null) continue;
            for (Note n : SONG) {
                if (n.tick != tick) continue;
                float pitch = (float) Math.pow(2.0, (n.note - 12) / 12.0);
                p.playNotifySound(n.instrument.getSoundEvent().value(), SoundSource.RECORDS, n.volume, pitch);
            }
        }
    }

    static void onStopped(ServerStoppedEvent e) {
        STARTED.clear();
    }

    /** Одно сообщение на все строки: одинаковые соседние строки не склеит мод на чат. */
    private static Component picture() {
        MutableComponent out = Component.empty();
        for (int y = 0; y < ART.length; y++) {
            if (y > 0) out.append("\n");
            String row = ART[y].replaceAll("\\.+$", "");
            for (int from = 0, to; from < row.length(); from = to) {
                char c = row.charAt(from);
                to = from;
                while (to < row.length() && row.charAt(to) == c) to++;
                int n = to - from;
                if (c == '.') {
                    // █ — 9 пикселей; обычный пробел 4, жирный 5
                    out.append(Component.literal(" ".repeat(n)));
                    out.append(Component.literal(" ".repeat(n)).withStyle(Style.EMPTY.withBold(true)));
                } else {
                    out.append(Component.literal("█".repeat(n)).withStyle(Style.EMPTY.withColor(color(c))));
                }
            }
        }
        return out;
    }

    private static int color(char c) {
        return switch (c) {
            case 'R' -> 0xE02028;
            case 'D' -> 0x8E1024;
            case 'C' -> 0x8FD8E8;
            case 'B' -> 0x4A8CA6;
            default -> 0xFFFFFF;
        };
    }

    private static Note bit(int tick, int note) { return new Note(tick, NoteBlockInstrument.BIT, note, 0.8F); }
    private static Note bass(int tick, int note) { return new Note(tick, NoteBlockInstrument.BASS, note, 1.0F); }
    private static Note drum(int tick) { return new Note(tick, NoteBlockInstrument.BASEDRUM, 12, 0.9F); }
    private static Note snare(int tick) { return new Note(tick, NoteBlockInstrument.SNARE, 12, 0.6F); }
    private static Note hat(int tick) { return new Note(tick, NoteBlockInstrument.HAT, 12, 0.35F); }
}
