package bench;

import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.GameMode;
import net.minestom.server.event.player.AsyncPlayerConfigurationEvent;
import net.minestom.server.event.server.ServerTickMonitorEvent;
import net.minestom.server.instance.block.Block;

/** The room that `crowd.blood` also is, and how long each tick of it takes. */
public final class Crowd {
    private static final StringBuilder line = new StringBuilder("TICKS");
    private static int ticks;

    public static void main(String[] args) {
        var server = MinecraftServer.init();
        var world = MinecraftServer.getInstanceManager().createInstanceContainer();
        world.setGenerator(unit -> {
            unit.modifier().fillHeight(-64, -63, Block.BEDROCK);
            unit.modifier().fillHeight(-63, -61, Block.DIRT);
            unit.modifier().fillHeight(-61, -60, Block.GRASS_BLOCK);
        });
        var events = MinecraftServer.getGlobalEventHandler();
        events.addListener(AsyncPlayerConfigurationEvent.class, event -> {
            var player = event.getPlayer();
            int n = Integer.parseInt(player.getUsername().replace("bot", ""));
            event.setSpawningInstance(world);
            player.setRespawnPoint(new Pos(n * 37 % 120 - 59.5, -60, n * 61 % 120 - 59.5));
            player.setGameMode(GameMode.CREATIVE);
        });
        events.addListener(ServerTickMonitorEvent.class, event -> {
            line.append(' ').append(Math.round(event.getTickMonitor().getTickTime() * 1000));
            if (++ticks % 20 != 0) return;
            System.out.println(line.append(" at ").append(System.nanoTime()));
            line.setLength(5);
        });
        server.start("127.0.0.1", 25590);
    }
}
