package dev.bali.module.misc;

import com.mojang.authlib.GameProfile;
import dev.bali.Bali;
import dev.bali.event.EventHandler;
import dev.bali.event.events.Events;
import dev.bali.module.Category;
import dev.bali.module.Module;
import dev.bali.setting.BoolSetting;
import dev.bali.util.ChatUtil;
import net.minecraft.client.sound.PositionedSoundInstance;
import net.minecraft.sound.SoundEvents;
import net.minecraft.util.Formatting;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;

public final class LoginLogout extends Module {
    private final BoolSetting logins = bool("Logins", true, "Players joining the server");
    private final BoolSetting logouts = bool("Logouts", true, "Players leaving the server");
    private final BoolSetting friendsOnly = bool("Friends Only", false, "Only friends (on a big server everyone is a lot)");
    private final BoolSetting friendSound = bool("Friend Sound", true, "Ping when a friend logs in");

    private static final int MAX_REAL = 3;
    private static final long QUIET_MS = 3000;

    private long quietUntil;
    private final Deque<String> recent = new ArrayDeque<>();

    public LoginLogout() {
        super("LoginLogout", "Chat message when players log in or out", Category.MISC);
    }

    public List<String> recent() { return List.copyOf(recent); }

    @Override
    protected void onEnable() { recent.clear(); }

    @EventHandler
    private void onJoin(Events.Join e) { quietUntil = System.currentTimeMillis() + QUIET_MS; }

    @EventHandler
    private void onListChange(Events.PlayerListChange e) {
        if (e.packetSize > MAX_REAL || System.currentTimeMillis() < quietUntil) return;
        if (e.joined ? !logins.on() : !logouts.on()) return;
        for (GameProfile p : e.players) {
            boolean friend = Bali.FRIENDS.isFriend(p.name());
            if (friendsOnly.on() && !friend) continue;
            String what = e.joined ? "logged in" : "logged out";
            ChatUtil.info((friend ? Formatting.AQUA : Formatting.WHITE) + p.name() + " " + (e.joined ? Formatting.GREEN : Formatting.RED) + what);
            recent.addFirst(p.name() + " " + what);
            while (recent.size() > 20) recent.removeLast();
            if (e.joined && friend && friendSound.on()) {
                mc.getSoundManager().play(PositionedSoundInstance.ui(SoundEvents.BLOCK_NOTE_BLOCK_PLING, 1.5f));
            }
        }
    }
}
