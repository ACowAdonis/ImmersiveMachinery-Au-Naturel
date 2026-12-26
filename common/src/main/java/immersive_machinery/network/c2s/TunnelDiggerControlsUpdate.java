package immersive_machinery.network.c2s;

import immersive_aircraft.cobalt.network.Message;
import immersive_machinery.entity.TunnelDigger;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Player;

public class TunnelDiggerControlsUpdate extends Message {
    private final int drillY;
    private final boolean drilling;

    public TunnelDiggerControlsUpdate(int drillY, boolean drilling) {
        this.drillY = drillY;
        this.drilling = drilling;
    }

    public TunnelDiggerControlsUpdate(FriendlyByteBuf b) {
        // Clamped at the boundary, because this value ends up as a loop bound in TunnelDigger.tick:
        //     for (int z = -Math.max(0, drillY) * 2; z <= 3; z++)
        //         for (int y = drillY - 1; y <= 1 + Math.max(0, drillY); y++)
        // An unclamped drillY of a few million from a crafted packet is a server freeze. The client
        // only ever sends -1, 0 or 1.
        drillY = Mth.clamp(b.readInt(), -1, 1);
        drilling = b.readBoolean();
    }

    @Override
    public void encode(FriendlyByteBuf b) {
        b.writeInt(drillY);
        b.writeBoolean(drilling);
    }

    @Override
    public void receive(Player e) {
        if (e.getRootVehicle() instanceof TunnelDigger entity) {
            entity.drillY = drillY;
            entity.drilling = drilling;
        }
    }
}
