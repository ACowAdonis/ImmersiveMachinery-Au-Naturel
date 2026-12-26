package immersive_machinery.network.c2s;

import immersive_aircraft.cobalt.network.Message;
import immersive_aircraft.cobalt.network.NetworkHandler;
import immersive_machinery.Common;
import immersive_machinery.entity.BambooBee;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

public class BambooBeeConfigurationUpdate extends Message {
    /** Squared range within which a player may reconfigure a bee. Generous against a ~4.5 reach. */
    private static final double REACH_SQR = 64.0;

    private final int id;
    private final BambooBee.Configuration configuration;

    public BambooBeeConfigurationUpdate(BambooBee bee) {
        this.id = bee.getId();
        this.configuration = bee.getConfiguration();
    }

    public BambooBeeConfigurationUpdate(FriendlyByteBuf b) {
        this.id = b.readInt();
        configuration = new BambooBee.Configuration();
        configuration.decode(b);
    }

    @Override
    public void encode(FriendlyByteBuf b) {
        b.writeInt(id);
        configuration.encode(b);
    }

    @Override
    public void receive(Player e) {
        if (e == null || e.level().isClientSide) {
            Common.networkManager.handleBambooBeeConfiguration(this);
        } else {
            // The sender must be able to reach the bee. Without this the packet reconfigures any
            // Bamboo Bee in the world by entity id, from any distance, with no check that the sender
            // owns it or has its screen open.
            Entity target = e.level().getEntity(id);
            if (!(target instanceof BambooBee bee) || bee.distanceToSqr(e) > REACH_SQR) {
                return;
            }
            bee.setConfiguration(configuration);

            // Update other players
            for (Player player :  e.level().players()) {
                if (player != e && player instanceof ServerPlayer serverPlayer && player.distanceToSqr(e) < 256) {
                    NetworkHandler.sendToPlayer(this, serverPlayer);
                }
            }
        }
    }

    public void read(Entity entity) {
        if (entity instanceof BambooBee bee) {
            bee.setConfiguration(configuration);
        }
    }

    public int getId() {
        return id;
    }
}
