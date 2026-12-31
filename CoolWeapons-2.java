package coolweapons;

import io.papermc.paper.event.player.PrePlayerAttackEntityEvent;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.title.Title;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.block.Block;
import org.bukkit.block.TileState;
import org.bukkit.block.data.BlockData;
import org.bukkit.inventory.EquipmentSlotGroup;
import java.time.Duration;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.*;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.*;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.*;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.Transformation;
import org.bukkit.util.Vector;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

public class CoolWeapons extends JavaPlugin implements Listener {
    /** Anything animated: runs every tick until tick() returns false. */
    private abstract static class Ticking {
        int age;
        abstract boolean tick();
        void end() {}
    }

    private NamespacedKey key;
    private final List<Ticking> running = new ArrayList<>();
    private final Set<UUID> windShots = new HashSet<>();
    private final Set<UUID> ownTnt = new HashSet<>();
    private final Set<UUID> fullSwing = new HashSet<>();
    private final Map<UUID, Integer> lastShot = new HashMap<>();
    private final Map<UUID, Integer> maceHits = new HashMap<>();
    private final Map<UUID, Titan> titans = new HashMap<>();
    private final Map<UUID, Integer> swordHits = new HashMap<>();
    private final Map<UUID, Watcher> watchers = new HashMap<>();

    @Override
    public void onEnable() {
        key = new NamespacedKey(this, "weapon");
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getScheduler().runTaskTimer(this, this::runAll, 1L, 1L);
    }

    @Override
    public void onDisable() {
        new ArrayList<>(running).forEach(Ticking::end);
        running.clear();
    }

    private void runAll() {
        for (Ticking t : new ArrayList<>(running)) {
            t.age++;
            if (!t.tick()) {
                t.end();
                running.remove(t);
            }
        }
    }

    private void later(Runnable task) {
        getServer().getScheduler().runTask(this, task);
    }

    // ================= items =================
    private ItemStack weapon(Material type, String id, String model, String name, NamedTextColor color) {
        ItemStack stack = new ItemStack(type);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(Component.text(name, color).decoration(TextDecoration.ITALIC, false));
        meta.setItemModel(NamespacedKey.fromString(model));
        meta.getPersistentDataContainer().set(key, PersistentDataType.STRING, id);
        if (id.equals("bow")) meta.addEnchant(Enchantment.QUICK_CHARGE, 3, true);
        if (id.equals("mace")) {
            // attack speed 1 / 2.4 = one full swing every 2.4 seconds (player base speed is 4)
            meta.addAttributeModifier(Attribute.ATTACK_SPEED, new AttributeModifier(new NamespacedKey(this, "mace_speed"),
                    1 / 2.4 - 4, AttributeModifier.Operation.ADD_NUMBER, EquipmentSlotGroup.MAINHAND));
            meta.addAttributeModifier(Attribute.ATTACK_DAMAGE, new AttributeModifier(new NamespacedKey(this, "mace_damage"),
                    5, AttributeModifier.Operation.ADD_NUMBER, EquipmentSlotGroup.MAINHAND));
        }
        stack.setItemMeta(meta);
        return stack;
    }

    private boolean is(ItemStack stack, String id) {
        return stack != null && stack.hasItemMeta()
                && id.equals(stack.getItemMeta().getPersistentDataContainer().get(key, PersistentDataType.STRING));
    }

    private static final List<String> WEAPONS = List.of("bow", "sword", "eye", "mace", "core");

    private ItemStack create(String id) {
        return switch (id) {
            case "bow" -> weapon(Material.CROSSBOW, id, "coolweapons:wind_bow", "Wind Bow", NamedTextColor.AQUA);
            case "sword" -> weapon(Material.NETHERITE_SWORD, id, "coolweapons:flower_rapier", "Rose Rapier", NamedTextColor.RED);
            case "eye" -> weapon(Material.STICK, id, "coolweapons:watcher_eye", "Watcher Eye", NamedTextColor.DARK_RED);
            case "mace" -> weapon(Material.MACE, id, "coolweapons:malware_mace", "Malware", NamedTextColor.GREEN);
            default -> weapon(Material.STICK, "core", "coolweapons:core", "Core", NamedTextColor.DARK_AQUA);
        };
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player p)) return true;
        String pick = args.length > 0 ? args[0].toLowerCase() : "all";
        String second = args.length > 1 ? args[1].toLowerCase() : "";
        if (pick.equals("place") && WEAPONS.contains(second)) place(p, second);
        else if (pick.equals("unplace")) unplace(p);
        else if (pick.equals("all")) WEAPONS.forEach(id -> p.getInventory().addItem(create(id)));
        else if (WEAPONS.contains(pick)) p.getInventory().addItem(create(pick));
        else p.sendMessage("/weapons <bow|sword|eye|mace|core|all>, /weapons place <weapon>, /weapons unplace");
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 1) return List.of("bow", "sword", "eye", "mace", "core", "all", "place", "unplace");
        if (args.length == 2 && args[0].equalsIgnoreCase("place")) return WEAPONS;
        return List.of();
    }

    // ================= weapons stuck in blocks =================
    private void place(Player p, String id) {
        Block block = p.getTargetBlockExact(6);
        if (block == null) {
            p.sendMessage("Look at a block first.");
            return;
        }
        Location at = block.getLocation().add(0.5, 0, 0.5);
        at.setY(block.getBoundingBox().getMaxY());
        at.setYaw(p.getLocation().getYaw() + 180);
        at.setPitch(0);

        // buried = which height of the model sits level with the block's surface
        float buried = 5, scale = 1, lean = 0, turn = 0, reach = 1;
        switch (id) {
            case "sword" -> { buried = 26; lean = (float) Math.PI + 0.15f; reach = 2f; }
            case "mace" -> { buried = 24; lean = (float) Math.PI - 0.2f; reach = 2.4f; }
            case "bow" -> lean = 0.3f;
            case "core" -> { scale = 0.8f; turn = 0.78f; }
            default -> { }
        }
        Quaternionf rotation = new Quaternionf().rotationZ(lean).rotateY(turn);
        Vector3f shift = rotation.transform(new Vector3f(0, (buried - 8) / 16f * scale, 0)).negate();
        Transformation pose = new Transformation(shift, rotation, new Vector3f(scale, scale, scale), new Quaternionf());
        float height = reach;
        ItemStack item = create(id);

        ItemDisplay shown = at.getWorld().spawn(at, ItemDisplay.class, d -> {
            d.setItemStack(item);
            d.setTransformation(pose);
        });
        at.getWorld().spawn(at, Interaction.class, spot -> {
            spot.setInteractionWidth(0.8f);
            spot.setInteractionHeight(height);
            spot.getPersistentDataContainer().set(new NamespacedKey(this, "placed"), PersistentDataType.STRING, id);
            spot.getPersistentDataContainer().set(new NamespacedKey(this, "display"), PersistentDataType.STRING,
                    shown.getUniqueId().toString());
        });
    }

    private String placedWeapon(Interaction spot) {
        return spot.getPersistentDataContainer().get(new NamespacedKey(this, "placed"), PersistentDataType.STRING);
    }

    private void removeStand(Interaction spot) {
        String display = spot.getPersistentDataContainer().get(new NamespacedKey(this, "display"), PersistentDataType.STRING);
        if (display != null) {
            Entity shown = Bukkit.getEntity(UUID.fromString(display));
            if (shown != null) shown.remove();
        }
        spot.remove();
    }

    private void unplace(Player p) {
        for (Entity near : p.getNearbyEntities(4, 4, 4)) {
            if (near instanceof Interaction spot && placedWeapon(spot) != null) removeStand(spot);
        }
    }

    @EventHandler
    public void onGrab(PlayerInteractEntityEvent e) {
        if (e.getHand() != EquipmentSlot.HAND || !(e.getRightClicked() instanceof Interaction spot)) return;
        String id = placedWeapon(spot);
        if (id == null) return;
        e.setCancelled(true);
        Player p = e.getPlayer();
        if (p.getInventory().firstEmpty() == -1) {
            p.sendActionBar(Component.text("Your inventory is full", NamedTextColor.RED));
            return;
        }
        p.getInventory().addItem(create(id));
        p.getWorld().playSound(spot.getLocation(), Sound.ITEM_TRIDENT_RETURN, 1.5f, 0.8f);
        p.getWorld().spawnParticle(Particle.END_ROD, spot.getLocation().add(0, 0.5, 0), 30, 0.3, 0.5, 0.3, 0.05);
        removeStand(spot); // delete this line to let everyone take a copy
    }

    // ================= helpers =================
    private boolean isMob(LivingEntity t) {
        return !(t instanceof Player) && !(t instanceof ArmorStand) && !(t instanceof AbstractVillager)
                && !(t instanceof Tameable pet && pet.isTamed());
    }

    private DamageSource magic(Entity owner) {
        return DamageSource.builder(DamageType.MAGIC).withCausingEntity(owner).withDirectEntity(owner).build();
    }

    private static Vector[] basis(Vector direction) {
        Vector d = direction.clone().normalize();
        Vector ref = Math.abs(d.getY()) > 0.95 ? new Vector(1, 0, 0) : new Vector(0, 1, 0);
        Vector u = d.getCrossProduct(ref).normalize();
        return new Vector[]{u, d.getCrossProduct(u).normalize()};
    }

    private static Vector around(Vector[] b, double angle, double radius) {
        return b[0].clone().multiply(Math.cos(angle) * radius).add(b[1].clone().multiply(Math.sin(angle) * radius));
    }

    private void dust(Location at, int from, int to, float size) {
        at.getWorld().spawnParticle(Particle.DUST_COLOR_TRANSITION, at, 1, 0, 0, 0, 0,
                new Particle.DustTransition(Color.fromRGB(from), Color.fromRGB(to), size));
    }

    private BlockDisplay block(Location at, Material type, Vector3f t, Quaternionf q, Vector3f s) {
        return at.getWorld().spawn(at, BlockDisplay.class, d -> {
            d.setBlock(type.createBlockData());
            d.setPersistent(false);
            d.setTeleportDuration(3);
            d.setTransformation(new Transformation(t, q, s, new Quaternionf()));
        });
    }

    private ItemDisplay model(Location at, String name, Vector3f t, Quaternionf q, Vector3f s) {
        ItemStack stack = new ItemStack(Material.PAPER);
        ItemMeta meta = stack.getItemMeta();
        meta.setItemModel(NamespacedKey.fromString("coolweapons:" + name));
        stack.setItemMeta(meta);
        return at.getWorld().spawn(at, ItemDisplay.class, d -> {
            d.setItemStack(stack);
            d.setPersistent(false);
            d.setTeleportDuration(3);
            d.setDisplayWidth(8f);
            d.setDisplayHeight(8f);
            d.setTransformation(new Transformation(t, q, s, new Quaternionf()));
        });
    }

    // ================= wind bow: TNT flanked by two wind charges =================
    @EventHandler(ignoreCancelled = true)
    public void onShoot(EntityShootBowEvent e) {
        if (!is(e.getBow(), "bow")) return;
        e.setCancelled(true);
        LivingEntity shooter = e.getEntity();
        int now = Bukkit.getCurrentTick();
        Integer before = lastShot.put(shooter.getUniqueId(), now);
        if (before != null && before == now) return; // old Multishot bows still fire only one salvo

        Vector aim = shooter.getEyeLocation().getDirection();
        Location start = shooter.getEyeLocation().add(aim.clone().multiply(2));
        World world = start.getWorld();
        TNTPrimed tnt = world.spawn(start.clone().subtract(0, 0.49, 0), TNTPrimed.class, t -> {
            t.setFuseTicks(80);
            t.setGravity(false);
            t.setSource(shooter);
            t.setVelocity(aim);
        });
        ownTnt.add(tnt.getUniqueId());
        Vector[] b = basis(aim);
        WindCharge[] pair = new WindCharge[2];
        for (int i = 0; i < 2; i++) {
            pair[i] = world.spawn(start.clone().add(around(b, i * Math.PI, 1.5)), WindCharge.class, c -> {
                c.setShooter(shooter);
                c.setVelocity(aim);
            });
            windShots.add(pair[i].getUniqueId());
        }
        running.add(new Salvo(shooter, tnt, pair, aim.clone()));
        for (int i = 0; i < 24; i++) {
            Vector o = around(b, i * Math.PI / 12, 1);
            world.spawnParticle(Particle.CLOUD, start.clone().add(o.clone().multiply(0.3)), 0, o.getX(), o.getY(), o.getZ(), 0.12);
        }
    }

    private class Salvo extends Ticking {
        private final LivingEntity owner;
        private final TNTPrimed tnt;
        private final WindCharge[] pair;
        private Vector heading;

        Salvo(LivingEntity owner, TNTPrimed tnt, WindCharge[] pair, Vector heading) {
            this.owner = owner;
            this.tnt = tnt;
            this.pair = pair;
            this.heading = heading;
        }

        @Override
        boolean tick() {
            if (!tnt.isValid()) return false;
            Location center = tnt.getLocation().add(0, 0.49, 0);
            World world = center.getWorld();
            center.getNearbyLivingEntities(40).stream()
                    .filter(t -> t != owner && isMob(t) && owner.hasLineOfSight(t))
                    .min(Comparator.comparingDouble(t -> t.getLocation().distanceSquared(center)))
                    .ifPresent(t -> {
                        Vector want = t.getBoundingBox().getCenter().subtract(center.toVector());
                        if (want.lengthSquared() > 0.01) heading = heading.multiply(0.6).add(want.normalize().multiply(0.4)).normalize();
                    });
            boolean blocked = world.rayTraceBlocks(center, heading, 1.3, FluidCollisionMode.NEVER, true) != null;
            boolean struck = center.getNearbyLivingEntities(1.2).stream().anyMatch(t -> t != owner && !(t instanceof ArmorStand));
            if (blocked || struck || age > 60) {
                tnt.setFuseTicks(0);
                return false;
            }
            tnt.setVelocity(heading);
            Vector[] b = basis(heading);
            for (int i = 0; i < pair.length; i++) {
                if (!pair[i].isValid()) continue;
                Vector next = center.toVector().add(heading).add(around(b, age * 0.6 + i * Math.PI, 1.5));
                pair[i].setVelocity(next.subtract(pair[i].getLocation().toVector()));
                dust(pair[i].getLocation(), 0x46F0DC, 0xFFFFFF, 1.2f);
            }
            world.spawnParticle(Particle.END_ROD, center, 2, 0.1, 0.1, 0.1, 0.01);
            return true;
        }

        @Override
        void end() {
            for (WindCharge charge : pair) {
                if (charge.isValid()) charge.explode();
                windShots.remove(charge.getUniqueId());
            }
        }
    }

    @EventHandler
    public void onExplode(EntityExplodeEvent e) {
        if (ownTnt.remove(e.getEntity().getUniqueId())) {
            e.blockList().clear(); // delete this line if the TNT should break blocks
            running.add(new Shockwave(e.getLocation()));
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onLand(ProjectileHitEvent e) {
        if (!(e.getEntity() instanceof WindCharge charge) || !windShots.contains(charge.getUniqueId())) return;
        if (e.getHitEntity() != null && ownTnt.contains(e.getHitEntity().getUniqueId())) {
            e.setCancelled(true);
            return;
        }
        windShots.remove(charge.getUniqueId());
        running.add(new Shockwave(charge.getLocation()));
    }

    private class Shockwave extends Ticking {
        private final Location at;

        Shockwave(Location at) {
            this.at = at;
            at.getWorld().spawnParticle(Particle.GUST_EMITTER_SMALL, at, 1);
        }

        @Override
        boolean tick() {
            double radius = age * 0.4;
            int points = (int) (radius * 14) + 8;
            for (int i = 0; i < points; i++) {
                double a = Math.PI * 2 * i / points;
                dust(at.clone().add(Math.cos(a) * radius, 0.15, Math.sin(a) * radius), 0x46F0DC, 0xFFFFFF, 1.3f);
            }
            for (int s = 0; s < 3; s++) {
                double a = age * 0.7 + s * Math.PI * 2 / 3;
                double r = 0.3 + age * 0.12;
                at.getWorld().spawnParticle(Particle.END_ROD,
                        at.clone().add(Math.cos(a) * r, age * 0.28, Math.sin(a) * r), 1, 0, 0, 0, 0);
            }
            return age < 12;
        }
    }

    // ================= hits: rapier and watcher eye =================
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onHit(EntityDamageByEntityEvent e) {
        if (e.getCause() != EntityDamageEvent.DamageCause.ENTITY_ATTACK
                && !DamageType.MACE_SMASH.equals(e.getDamageSource().getDamageType())) return;
        if (!(e.getDamager() instanceof Player p) || !(e.getEntity() instanceof LivingEntity target)) return;
        ItemStack held = p.getInventory().getItemInMainHand();
        if (is(held, "sword")) {
            int hits = swordHits.merge(p.getUniqueId(), 1, Integer::sum);
            p.sendActionBar(Component.text("Rose bind " + ((hits - 1) % 30 + 1) + "/30", NamedTextColor.RED));
            running.add(new Petals(target.getLocation().add(0, 1.2, 0), 10, 0.5));
            if (hits % 30 == 0) later(() -> running.add(new RoseBind(p, target)));
            else if (hits % 5 == 0) later(() -> fullBloom(p));
        } else if (is(held, "eye")) {
            later(() -> {
                Watcher watcher = watchers.get(p.getUniqueId());
                if (watcher != null) {
                    watcher.retarget(target);
                } else {
                    Watcher fresh = new Watcher(p, target);
                    watchers.put(p.getUniqueId(), fresh);
                    running.add(fresh);
                }
            });
        } else if (is(held, "mace") && fullSwing.remove(p.getUniqueId())) {
            int hits = maceHits.merge(p.getUniqueId(), 1, Integer::sum);
            p.sendActionBar(Component.text("Malware " + ((hits - 1) % 5 + 1) + "/5", NamedTextColor.GREEN));
            if (hits % 5 == 0) later(() -> running.add(new Malware(target)));
        } else if (is(held, "core")) {
            later(() -> {
                if (titans.containsKey(p.getUniqueId()) || !target.isValid() || target.isDead()) return;
                Titan titan = new Titan(p, target);
                titans.put(p.getUniqueId(), titan);
                running.add(titan);
            });
        }
    }

    private void fullBloom(Player p) {
        Location at = p.getLocation().add(0, 1, 0);
        p.getWorld().spawnParticle(Particle.SPORE_BLOSSOM_AIR, at, 300, 3, 1, 3);
        running.add(new Petals(at, 60, 3));
        for (LivingEntity t : at.getNearbyLivingEntities(5)) {
            if (!isMob(t)) continue;
            t.setNoDamageTicks(0);
            t.damage(8, magic(p));
        }
        p.addPotionEffect(new PotionEffect(PotionEffectType.REGENERATION, 80, 1));
    }

    /** Vines grow up the victim and roses bloom on them. */
    private class RoseBind extends Ticking {
        private static final int SEGMENTS = 48;
        private final Player owner;
        private final LivingEntity victim;
        private final List<Display> parts = new ArrayList<>();
        private final double radius, height;
        private int built;

        RoseBind(Player owner, LivingEntity victim) {
            this.owner = owner;
            this.victim = victim;
            radius = victim.getWidth() / 2 + 0.2;
            height = victim.getHeight() + 0.1;
            victim.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 100, 9));
            victim.getWorld().playSound(victim.getLocation(), Sound.BLOCK_AZALEA_LEAVES_BREAK, 2f, 0.6f);
        }

        private Vector3f point(int i) {
            double a = i * 0.5;
            return new Vector3f((float) (Math.cos(a) * radius), (float) (height * i / SEGMENTS), (float) (Math.sin(a) * radius));
        }

        private void grow(Location at, int i) {
            Vector3f a = point(i);
            Vector3f d = point(i + 1).sub(a);
            float length = d.length();
            Quaternionf q = new Quaternionf().rotationTo(new Vector3f(0, 1, 0), d.normalize());
            Vector3f corner = q.transform(new Vector3f(0.06f, 0, 0.06f));
            parts.add(block(at, Material.MOSS_BLOCK, new Vector3f(a).sub(corner), q, new Vector3f(0.12f, length * 1.15f, 0.12f)));
            if (i % 4 == 1) {
                parts.add(block(at, Material.AZALEA_LEAVES, new Vector3f(a).sub(0.1f, 0.1f, 0.1f),
                        new Quaternionf(), new Vector3f(0.2f, 0.2f, 0.2f)));
            }
            if (i % 7 == 3) {
                Vector3f out = new Vector3f(a.x, 0, a.z).normalize();
                parts.add(model(at, "rose", new Vector3f(a).add(new Vector3f(out).mul(0.1f)),
                        new Quaternionf().rotationTo(new Vector3f(0, 1, 0), out), new Vector3f(0.8f, 0.8f, 0.8f)));
            }
        }

        @Override
        boolean tick() {
            if (!victim.isValid() || victim.isDead() || age > 100) return false;
            Location at = victim.getLocation();
            at.setYaw(0);
            at.setPitch(0);
            for (int n = 0; n < 2 && built < SEGMENTS; n++) grow(at, built++);
            parts.forEach(d -> d.teleport(at));
            if (victim instanceof Mob) victim.setVelocity(new Vector(0, Math.min(0, victim.getVelocity().getY()), 0));
            if (age % 20 == 0) {
                victim.setNoDamageTicks(0);
                victim.damage(3, magic(owner));
            }
            if (age % 10 == 0) running.add(new Petals(at.clone().add(0, height, 0), 4, radius));
            return true;
        }

        @Override
        void end() {
            Location mid = victim.getLocation().add(0, height / 2, 0);
            mid.getWorld().spawnParticle(Particle.BLOCK, mid, 60, 0.5, 0.6, 0.5, Material.RED_CONCRETE.createBlockData());
            if (isEnabled()) running.add(new Petals(mid, 40, 0.8));
            parts.forEach(Entity::remove);
        }
    }

    /** Giant eye: opens, looks around, locks on, fires, closes. */
    private class Watcher extends Ticking {
        private static final float SIZE = 5f;
        private static final float IRIS_DISTANCE = 7.6f / 16f * SIZE;
        private final Player owner;
        private LivingEntity target;
        private final ItemDisplay ball, iris;
        private final Vector offset, position;
        private final BossBar bar;

        Watcher(Player owner, LivingEntity target) {
            this.owner = owner;
            this.target = target;
            Vector away = target.getLocation().toVector().subtract(owner.getLocation().toVector()).setY(0);
            if (away.lengthSquared() < 0.1) away = owner.getLocation().getDirection().setY(0);
            if (away.lengthSquared() < 0.1) away = new Vector(0, 0, 1);
            offset = away.normalize().multiply(6).setY(6.5);
            position = target.getLocation().toVector().add(offset);
            Location at = aim();
            ball = model(at, "giant_eye", new Vector3f(), new Quaternionf(), new Vector3f());
            iris = model(at, "giant_iris", new Vector3f(), new Quaternionf(), new Vector3f());
            ball.setBrightness(new Display.Brightness(13, 13));
            iris.setBrightness(new Display.Brightness(15, 15));
            bar = BossBar.bossBar(Component.text("The Watcher is watching", NamedTextColor.RED), 1f,
                    BossBar.Color.RED, BossBar.Overlay.PROGRESS);
            owner.showBossBar(bar);
        }

        private Location aim() {
            Location at = position.toLocation(target.getWorld());
            at.setDirection(target.getBoundingBox().getCenter().subtract(position));
            return at;
        }

        private void set(Display d, Vector3f t, Quaternionf q, Vector3f s, int ticks) {
            d.setInterpolationDelay(0);
            d.setInterpolationDuration(ticks);
            d.setTransformation(new Transformation(t, q, s, new Quaternionf()));
        }

        /** open: 0 = gone, 1 = full. lid: 1 = open, near 0 = blinking. */
        private void pose(float open, float lid, float yaw, float pitch, float pupil, int ticks) {
            set(ball, new Vector3f(), new Quaternionf(), new Vector3f(SIZE * open, SIZE * open * lid, SIZE * open), ticks);
            Quaternionf q = new Quaternionf().rotationYXZ(yaw, pitch, 0);
            set(iris, q.transform(new Vector3f(0, 0, IRIS_DISTANCE * open)), q,
                    new Vector3f(SIZE * open * pupil, SIZE * open * pupil * lid, SIZE * open), ticks);
        }

        private float jitter(float amount) {
            return (ThreadLocalRandom.current().nextFloat() * 2 - 1) * amount;
        }

        void retarget(LivingEntity next) {
            if (next.equals(target)) return;
            target = next;
            age = 43;
            pose(1, 1, 0, 0, 1, 6);
        }

        @Override
        boolean tick() {
            if (!owner.isOnline() || !ball.isValid() || !target.getWorld().equals(ball.getWorld()) || age > 200) return false;
            boolean alive = target.isValid() && !target.isDead();
            if (!alive && age < 189) age = 189;
            if (alive) position.add(target.getLocation().toVector().add(offset).subtract(position).multiply(0.3));
            Location at = aim();
            ball.teleport(at);
            iris.teleport(at);
            bar.progress(Math.max(0f, Math.min(1f, 1 - age / 200f)));
            World world = at.getWorld();
            Vector look = at.getDirection();
            Vector front = position.clone().add(look.clone().multiply(IRIS_DISTANCE + 0.25));

            if (age == 2) {
                pose(1, 1, 0, 0, 1, 10);
                world.playSound(at, Sound.ENTITY_ELDER_GUARDIAN_CURSE, 0.8f, 0.7f);
                world.spawnParticle(Particle.PORTAL, at, 200, 1.5, 1.5, 1.5, 1);
            }
            if (age > 12 && age < 50 && age % 7 == 0) pose(1, 1, jitter(0.25f), jitter(0.2f), 1, 3);
            if (age == 31) pose(1, 0.06f, 0, 0, 1, 2);
            if (age == 34) pose(1, 1, 0, 0, 1, 2);
            if (age == 50) {
                pose(1, 1, 0, 0, 1, 3);
                world.playSound(at, Sound.BLOCK_BEACON_ACTIVATE, 2f, 0.6f);
            }
            if (age == 54) pose(1, 1, 0, 0, 0.6f, 15);
            if (age >= 50 && age < 70) {
                double reach = 0.3 + 2.0 * (70 - age) / 20.0;
                for (int i = 0; i < 8; i++) {
                    Vector spark = new Vector(jitter(1), jitter(1), jitter(1)).normalize().multiply(reach);
                    dust(front.clone().add(spark).toLocation(world), 0xFF2030, 0x300008, 1.2f);
                }
            }
            if (age >= 70 && age < 190) {
                if (age == 70) {
                    target.addPotionEffect(new PotionEffect(PotionEffectType.GLOWING, 120, 0));
                    world.playSound(at, Sound.ENTITY_WARDEN_SONIC_CHARGE, 1.5f, 1.4f);
                }
                Vector end = target.getBoundingBox().getCenter();
                Vector step = end.clone().subtract(front);
                int count = Math.max(1, (int) (step.length() / 0.3));
                step.multiply(1.0 / count);
                for (int i = 0; i <= count; i++) {
                    Location spot = front.clone().add(step.clone().multiply(i)).toLocation(world);
                    dust(spot, 0xFF1828, 0x60000C, 1.6f);
                    if ((i + age) % 7 == 0) world.spawnParticle(Particle.END_ROD, spot, 1, 0, 0, 0, 0);
                }
                world.spawnParticle(Particle.ELECTRIC_SPARK, end.toLocation(world), 8, 0.3, 0.3, 0.3, 0.1);
                if (age % 10 == 0) {
                    target.setNoDamageTicks(0);
                    target.damage(3, magic(owner));
                }
                if (age % 10 == 5) pose(1, 1, jitter(0.04f), jitter(0.04f), 0.6f, 3);
            }
            if (age == 190) {
                pose(0, 1, 0, 0, 1, 8);
                world.playSound(at, Sound.BLOCK_BEACON_DEACTIVATE, 2f, 0.6f);
            }
            return true;
        }

        @Override
        void end() {
            ball.remove();
            iris.remove();
            owner.hideBossBar(bar);
            watchers.remove(owner.getUniqueId(), this);
        }
    }

    // ================= rose petals =================
    private ItemDisplay sprite(Location at, String name, float size) {
        ItemDisplay d = model(at, name, new Vector3f(), new Quaternionf(), new Vector3f(size, size, size));
        d.setBillboard(Display.Billboard.CENTER);
        d.setBrightness(new Display.Brightness(15, 15));
        return d;
    }

    private static double rand(double amount) {
        return (ThreadLocalRandom.current().nextDouble() * 2 - 1) * amount;
    }

    private class Petals extends Ticking {
        private final List<ItemDisplay> petals = new ArrayList<>();
        private final List<Vector> speeds = new ArrayList<>();

        Petals(Location at, int count, double spread) {
            for (int i = 0; i < count; i++) {
                Location spot = at.clone().add(rand(spread), rand(spread * 0.6), rand(spread));
                petals.add(sprite(spot, "petal" + (i % 2), 0.35f));
                speeds.add(new Vector(rand(0.1), 0.08 + rand(0.05), rand(0.1)));
            }
        }

        @Override
        boolean tick() {
            for (int i = 0; i < petals.size(); i++) {
                ItemDisplay petal = petals.get(i);
                Vector speed = speeds.get(i).multiply(0.93);
                speed.setY(Math.max(-0.06, speed.getY() - 0.01));
                petal.teleport(petal.getLocation().add(speed));
                if (age % 5 == 1) {
                    petal.setInterpolationDelay(0);
                    petal.setInterpolationDuration(5);
                    petal.setTransformation(new Transformation(new Vector3f(), new Quaternionf().rotationZ((float) rand(3)),
                            new Vector3f(0.35f, 0.35f, 0.35f), new Quaternionf()));
                }
            }
            return age < 30;
        }

        @Override
        void end() {
            petals.forEach(Entity::remove);
        }
    }

    // ================= malware mace =================
    @EventHandler
    public void beforeHit(PrePlayerAttackEntityEvent e) {
        if (e.getPlayer().getAttackCooldown() >= 0.9f) fullSwing.add(e.getPlayer().getUniqueId());
        else fullSwing.remove(e.getPlayer().getUniqueId());
    }

    private void shuffleHotbar(Player p) {
        List<ItemStack> hotbar = new ArrayList<>();
        for (int i = 0; i < 9; i++) hotbar.add(p.getInventory().getItem(i));
        Collections.shuffle(hotbar); // only reorders, nothing is lost
        for (int i = 0; i < 9; i++) p.getInventory().setItem(i, hotbar.get(i));
        p.playSound(p.getLocation(), Sound.BLOCK_NOTE_BLOCK_BIT, 1f, 0.5f + ThreadLocalRandom.current().nextFloat());
    }

    private class Malware extends Ticking {
        private final LivingEntity victim;
        private final List<ItemDisplay> bits = new ArrayList<>();

        Malware(LivingEntity victim) {
            this.victim = victim;
            victim.addPotionEffect(new PotionEffect(PotionEffectType.LEVITATION, 40, 2));
            victim.getWorld().playSound(victim.getLocation(), Sound.ENTITY_ILLUSIONER_MIRROR_MOVE, 2f, 0.7f);
            for (int i = 0; i < 28; i++) bits.add(sprite(victim.getLocation(), "glitch" + (i % 4), 0.3f));
            if (victim instanceof Player p) {
                p.showTitle(Title.title(Component.text("\uE000").font(Key.key("coolweapons", "flash")), Component.empty(),
                        Title.Times.times(Duration.ZERO, Duration.ofMillis(150), Duration.ofMillis(1500))));
            }
        }

        @Override
        boolean tick() {
            if (!victim.isValid() || victim.isDead() || age > 50) return false;
            Location base = victim.getLocation();
            double radius = victim.getWidth() / 2 + 0.7;
            for (int i = 0; i < bits.size(); i++) {
                double phase = (double) i / bits.size();
                double angle = age * 0.45 + i * Math.PI + phase * Math.PI * 4;
                double y = ((phase + age * 0.025) % 1.0) * (victim.getHeight() + 0.6);
                bits.get(i).teleport(base.clone().add(Math.cos(angle) * radius, y, Math.sin(angle) * radius));
            }
            if (victim instanceof Player p && age % 5 == 1 && age <= 36) shuffleHotbar(p);
            return true;
        }

        @Override
        void end() {
            bits.forEach(Entity::remove);
        }
    }

    // ================= the core: block titan =================
    private static class Part {
        BlockDisplay display;
        int group; // 0 body, 1 left hand, 2 right hand
        Vector3f center, size;
        Quaternionf tilt;
    }

    private BlockData blockUnder(Player p) {
        Location at = p.getLocation().subtract(0, 0.2, 0);
        for (int i = 0; i < 16; i++) {
            Block b = at.getBlock();
            if (b.getType().isSolid()) {
                // chests and other block entities are invisible in displays
                return b.getState() instanceof TileState ? Material.STONE.createBlockData() : b.getType().createBlockData();
            }
            at.subtract(0, 1, 0);
        }
        return Material.STONE.createBlockData();
    }

    private void trueDamage(LivingEntity victim, double amount, Player owner) {
        if (victim.isInvulnerable()) return;
        if (victim instanceof Player p && (p.getGameMode() == GameMode.CREATIVE || p.getGameMode() == GameMode.SPECTATOR)) return;
        double absorbed = Math.min(victim.getAbsorptionAmount(), amount);
        if (victim.getHealth() > amount - absorbed) {
            victim.setAbsorptionAmount(victim.getAbsorptionAmount() - absorbed);
            victim.setHealth(victim.getHealth() - (amount - absorbed));
            victim.playHurtAnimation(0);
        } else {
            victim.setNoDamageTicks(0);
            victim.damage(10000, magic(owner));
        }
    }

    private class Titan extends Ticking {
        private final Player owner;
        private final LivingEntity victim;
        private final Location base;
        private final BlockData rock;
        private final List<Part> parts = new ArrayList<>();
        private Location held;

        Titan(Player owner, LivingEntity victim) {
            this.owner = owner;
            this.victim = victim;
            Vector away = victim.getLocation().toVector().subtract(owner.getLocation().toVector()).setY(0);
            if (away.lengthSquared() < 0.1) away = owner.getLocation().getDirection().setY(0);
            if (away.lengthSquared() < 0.1) away = new Vector(0, 0, 1);
            away.normalize();
            base = victim.getLocation().add(away.clone().multiply(7));
            base.setDirection(away.clone().multiply(-1));
            rock = blockUnder(owner);
            build();
            victim.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 90, 4));
        }

        private void build() {
            BlockData glow = Material.SEA_LANTERN.createBlockData();
            BlockData dark = Material.BLACK_CONCRETE.createBlockData();
            add(0, rock, 0f, 0.35f, 0f, 5.8f, 0.7f, 3.6f, 0f);
            add(0, rock, 0f, 1.05f, 0f, 3.8f, 0.8f, 2.6f, 0f);
            add(0, rock, 0f, 1.9f, 0f, 2.3f, 1f, 1.8f, 0f);
            add(0, rock, 0f, 3f, 0f, 1.3f, 1.4f, 1.1f, 0f);
            add(0, rock, 0f, 4.2f, 0f, 1.8f, 1.1f, 1.3f, 0f);
            add(0, rock, 0f, 5.45f, 0f, 2.2f, 1.5f, 1.4f, 0f);
            add(0, rock, 0f, 6.65f, 0f, 1.5f, 1f, 1.2f, 0f);
            add(0, rock, 0f, 7.65f, 0f, 0.7f, 1.3f, 0.7f, 0f);
            add(0, rock, 0f, 9.15f, 0f, 2.1f, 1.8f, 1.6f, 0f);
            add(0, rock, -3.2f, 0.3f, 1.3f, 0.9f, 0.6f, 0.9f, 20f);
            add(0, rock, 3.1f, 0.25f, -1f, 0.8f, 0.5f, 0.8f, -25f);
            add(0, rock, 2.5f, 0.2f, 1.9f, 0.6f, 0.45f, 0.6f, 35f);
            add(0, rock, -2.2f, 0.2f, -1.9f, 0.6f, 0.4f, 0.6f, -15f);
            add(0, rock, -1.05f, 9.9f, 0f, 0.55f, 1.3f, 0.5f, 18f);
            add(0, rock, -1.3f, 10.95f, 0f, 0.38f, 1f, 0.38f, 20f);
            add(0, rock, -1.48f, 11.7f, 0f, 0.2f, 0.65f, 0.2f, 24f);
            add(0, glow, -0.5f, 9.25f, 0.82f, 0.56f, 0.56f, 0.1f, 0f);
            add(0, dark, -0.5f, 9.25f, 0.9f, 0.2f, 0.2f, 0.1f, 0f);
            add(0, glow, -0.68f, 5.15f, 0.76f, 0.1f, 1.5f, 0.1f, 0f);
            add(0, glow, -0.52f, 5.9f, 0.76f, 0.34f, 0.1f, 0.1f, 0f);
            add(0, glow, -0.46f, 4.34f, 0.76f, 0.55f, 0.1f, 0.1f, -32f);
            add(0, rock, 1.05f, 9.9f, 0f, 0.55f, 1.3f, 0.5f, -18f);
            add(0, rock, 1.3f, 10.95f, 0f, 0.38f, 1f, 0.38f, -20f);
            add(0, rock, 1.48f, 11.7f, 0f, 0.2f, 0.65f, 0.2f, -24f);
            add(0, glow, 0.5f, 9.25f, 0.82f, 0.56f, 0.56f, 0.1f, 0f);
            add(0, dark, 0.5f, 9.25f, 0.9f, 0.2f, 0.2f, 0.1f, 0f);
            add(0, glow, 0.68f, 5.15f, 0.76f, 0.1f, 1.5f, 0.1f, 0f);
            add(0, glow, 0.52f, 5.9f, 0.76f, 0.34f, 0.1f, 0.1f, 0f);
            add(0, glow, 0.46f, 4.34f, 0.76f, 0.55f, 0.1f, 0.1f, 32f);
            add(0, glow, 0f, 5.25f, 0.76f, 0.5f, 0.5f, 0.14f, 45f);
            add(1, rock, 0f, 0f, 0f, 1.8f, 1.9f, 0.8f, 0f);
            add(1, rock, 0.27f, 1.272f, 0f, 0.92f, 0.74f, 0.7f, 78f);
            add(1, rock, 0.428f, 2.015f, 0f, 0.72f, 0.58f, 0.55f, 78f);
            add(1, rock, 0.54f, 2.539f, 0f, 0.44f, 0.36f, 0.36f, 78f);
            add(1, rock, -0.955f, 0.955f, 0f, 1.15f, 0.74f, 0.7f, 135f);
            add(1, rock, -1.626f, 1.626f, 0f, 0.9f, 0.58f, 0.55f, 135f);
            add(1, rock, -2.1f, 2.1f, 0f, 0.55f, 0.36f, 0.36f, 135f);
            add(1, rock, -1.369f, 0.048f, 0f, 1.242f, 0.74f, 0.7f, 178f);
            add(1, rock, -2.395f, 0.084f, 0f, 0.972f, 0.58f, 0.55f, 178f);
            add(1, rock, -3.118f, 0.109f, 0f, 0.594f, 0.36f, 0.36f, 178f);
            add(1, rock, -1.003f, -0.903f, 0f, 1.15f, 0.74f, 0.7f, 222f);
            add(1, rock, -1.709f, -1.539f, 0f, 0.9f, 0.58f, 0.55f, 222f);
            add(1, rock, -2.207f, -1.987f, 0f, 0.55f, 0.36f, 0.36f, 222f);
            add(1, rock, 0.268f, -1.259f, 0f, 0.862f, 0.74f, 0.7f, 282f);
            add(1, rock, 0.416f, -1.956f, 0f, 0.675f, 0.58f, 0.55f, 282f);
            add(1, rock, 0.52f, -2.448f, 0f, 0.413f, 0.36f, 0.36f, 282f);
            add(2, rock, 0f, 0f, 0f, 1.8f, 1.9f, 0.8f, 0f);
            add(2, rock, -0.27f, 1.272f, 0f, 0.92f, 0.74f, 0.7f, 102f);
            add(2, rock, -0.428f, 2.015f, 0f, 0.72f, 0.58f, 0.55f, 102f);
            add(2, rock, -0.54f, 2.539f, 0f, 0.44f, 0.36f, 0.36f, 102f);
            add(2, rock, 0.955f, 0.955f, 0f, 1.15f, 0.74f, 0.7f, 45f);
            add(2, rock, 1.626f, 1.626f, 0f, 0.9f, 0.58f, 0.55f, 45f);
            add(2, rock, 2.1f, 2.1f, 0f, 0.55f, 0.36f, 0.36f, 45f);
            add(2, rock, 1.369f, 0.048f, 0f, 1.242f, 0.74f, 0.7f, 2f);
            add(2, rock, 2.395f, 0.084f, 0f, 0.972f, 0.58f, 0.55f, 2f);
            add(2, rock, 3.118f, 0.109f, 0f, 0.594f, 0.36f, 0.36f, 2f);
            add(2, rock, 1.003f, -0.903f, 0f, 1.15f, 0.74f, 0.7f, -42f);
            add(2, rock, 1.709f, -1.539f, 0f, 0.9f, 0.58f, 0.55f, -42f);
            add(2, rock, 2.207f, -1.987f, 0f, 0.55f, 0.36f, 0.36f, -42f);
            add(2, rock, -0.268f, -1.259f, 0f, 0.862f, 0.74f, 0.7f, -102f);
            add(2, rock, -0.416f, -1.956f, 0f, 0.675f, 0.58f, 0.55f, -102f);
            add(2, rock, -0.52f, -2.448f, 0f, 0.413f, 0.36f, 0.36f, -102f);
        }

        private void add(int group, BlockData block, float x, float y, float z, float w, float h, float d, float tilt) {
            Part part = new Part();
            part.group = group;
            part.center = new Vector3f(x, y, z);
            part.size = new Vector3f(w, h, d);
            part.tilt = new Quaternionf().rotationZ((float) Math.toRadians(tilt));
            Transformation buried = place(part, rest(group).add(0, -14, 0), new Quaternionf());
            part.display = base.getWorld().spawn(base, BlockDisplay.class, e -> {
                e.setBlock(block);
                e.setPersistent(false);
                e.setDisplayWidth(24f);
                e.setDisplayHeight(28f);
                e.setTransformation(buried);
                if (block.getMaterial() == Material.SEA_LANTERN) e.setBrightness(new Display.Brightness(15, 15));
            });
            parts.add(part);
        }

        private Vector3f rest(int group) {
            if (group == 0) return new Vector3f();
            return new Vector3f(group == 1 ? -3.8f : 3.8f, 7.2f, 0.4f);
        }

        private Transformation place(Part p, Vector3f origin, Quaternionf turn) {
            Quaternionf rotation = new Quaternionf(turn).mul(p.tilt);
            Vector3f center = turn.transform(new Vector3f(p.center)).add(origin);
            Vector3f corner = rotation.transform(new Vector3f(p.size).mul(0.5f));
            return new Transformation(center.sub(corner), rotation, new Vector3f(p.size), new Quaternionf());
        }

        private void move(int group, Vector3f origin, Quaternionf turn, int ticks) {
            for (Part p : parts) {
                if (p.group != group) continue;
                p.display.setInterpolationDelay(0);
                p.display.setInterpolationDuration(ticks);
                p.display.setTransformation(place(p, origin, turn));
            }
        }

        /** Sends both hands to the victim, palms facing each other, this far apart from its middle. */
        private void hands(float spread, float lift, int ticks) {
            Location v = victim.getLocation();
            Vector3f t = new Vector3f((float) (v.getX() - base.getX()), (float) (v.getY() - base.getY()), (float) (v.getZ() - base.getZ()));
            new Quaternionf().rotationY((float) Math.toRadians(base.getYaw())).transform(t);
            t.add(0, (float) victim.getHeight() / 2 + lift, 0);
            move(1, new Vector3f(t).add(-spread, 0, 0), new Quaternionf().rotationY((float) Math.PI / 2), ticks);
            move(2, new Vector3f(t).add(spread, 0, 0), new Quaternionf().rotationY((float) -Math.PI / 2), ticks);
        }

        @Override
        boolean tick() {
            if (!owner.isOnline() || !victim.getWorld().equals(base.getWorld())) return false;
            World world = base.getWorld();
            boolean alive = victim.isValid() && !victim.isDead();
            if (!alive) held = null;
            if (!alive && age < 60) age = 109;
            if (age == 2) {
                for (int g = 0; g < 3; g++) move(g, rest(g), new Quaternionf(), 30);
                world.playSound(base, Sound.ENTITY_WARDEN_EMERGE, 3f, 0.7f);
            }
            if (age < 34 && age % 2 == 0) world.spawnParticle(Particle.BLOCK, base.clone().add(0, 0.3, 0), 60, 2.5, 0.3, 2.5, rock);
            if (age == 36) {
                for (int g = 1; g < 3; g++) move(g, rest(g).add(0, 0.7f, 0), new Quaternionf(), 8);
                world.playSound(base, Sound.ENTITY_IRON_GOLEM_REPAIR, 3f, 0.5f);
            }
            if (age == 46) {
                hands(5f, 2.5f, 12);
                world.playSound(base, Sound.ENTITY_WARDEN_SONIC_CHARGE, 2f, 0.6f);
            }
            if (age == 60) hands((float) Math.max(0.85, victim.getWidth() / 2 + 0.45), 0, 4);
            if (age == 64 && alive) {
                held = victim.getLocation();
                Location mid = victim.getLocation().add(0, victim.getHeight() / 2, 0);
                world.spawnParticle(Particle.BLOCK, mid, 150, 0.8, 0.8, 0.8, rock);
                world.spawnParticle(Particle.EXPLOSION, mid, 4, 0.5, 0.5, 0.5);
                world.playSound(mid, Sound.ENTITY_GENERIC_EXPLODE, 2f, 0.6f);
                trueDamage(victim, 8, owner); // four hearts
            }
            if (age > 64 && age < 90 && held != null && held.distanceSquared(victim.getLocation()) > 0.04) {
                Location back = held.clone();
                back.setYaw(victim.getLocation().getYaw());
                back.setPitch(victim.getLocation().getPitch());
                victim.teleport(back);
            }
            if (age == 90) for (int g = 1; g < 3; g++) move(g, rest(g), new Quaternionf(), 14);
            if (age == 110) {
                for (int g = 0; g < 3; g++) move(g, rest(g).add(0, -14, 0), new Quaternionf(), 30);
                world.playSound(base, Sound.ENTITY_IRON_GOLEM_DEATH, 3f, 0.5f);
            }
            if (age > 110 && age % 3 == 0) world.spawnParticle(Particle.BLOCK, base.clone().add(0, 0.5, 0), 40, 2.5, 0.5, 2.5, rock);
            return age <= 142;
        }

        @Override
        void end() {
            parts.forEach(p -> p.display.remove());
            titans.remove(owner.getUniqueId(), this);
        }
    }
}
