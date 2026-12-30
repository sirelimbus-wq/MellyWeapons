package coolweapons;

import net.kyori.adventure.bossbar.BossBar;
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
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.components.CustomModelDataComponent;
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
        if (id.equals("bow")) {
            meta.addEnchant(Enchantment.MULTISHOT, 1, true);
            meta.addEnchant(Enchantment.QUICK_CHARGE, 3, true);
        }
        if (id.equals("cards")) meta.setMaxStackSize(52);
        stack.setItemMeta(meta);
        if (id.equals("cards")) stack.setAmount(52);
        return stack;
    }

    private boolean is(ItemStack stack, String id) {
        return stack != null && stack.hasItemMeta()
                && id.equals(stack.getItemMeta().getPersistentDataContainer().get(key, PersistentDataType.STRING));
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player p)) return true;
        String pick = args.length > 0 ? args[0].toLowerCase() : "all";
        if (!List.of("bow", "sword", "eye", "cards", "all").contains(pick)) return false;
        boolean all = pick.equals("all");
        if (all || pick.equals("bow"))
            p.getInventory().addItem(weapon(Material.CROSSBOW, "bow", "coolweapons:wind_bow", "Wind Bow", NamedTextColor.AQUA));
        if (all || pick.equals("sword"))
            p.getInventory().addItem(weapon(Material.NETHERITE_SWORD, "sword", "coolweapons:flower_rapier", "Rose Rapier", NamedTextColor.RED));
        if (all || pick.equals("eye"))
            p.getInventory().addItem(weapon(Material.STICK, "eye", "coolweapons:watcher_eye", "Watcher Eye", NamedTextColor.DARK_RED));
        if (all || pick.equals("cards"))
            p.getInventory().addItem(weapon(Material.SNOWBALL, "cards", "cards:card", "Charged Deck", NamedTextColor.LIGHT_PURPLE));
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String label, String[] args) {
        return args.length == 1 ? List.of("bow", "sword", "eye", "cards", "all") : List.of();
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

    // ================= wind bow =================
    @EventHandler(ignoreCancelled = true)
    public void onShoot(EntityShootBowEvent e) {
        if (!is(e.getBow(), "bow")) return;
        LivingEntity shooter = e.getEntity();
        Vector v = e.getProjectile().getVelocity();
        if (v.lengthSquared() < 0.1) v = shooter.getEyeLocation().getDirection();
        v.normalize();
        e.setCancelled(true);
        WindCharge charge = shooter.launchProjectile(WindCharge.class, v.clone().multiply(1.2));
        windShots.add(charge.getUniqueId());
        running.add(new ChargeTrail(charge, shooter));

        Location mouth = shooter.getEyeLocation().add(v.clone().multiply(1.3));
        Vector[] b = basis(v);
        for (int i = 0; i < 24; i++) {
            Vector o = around(b, i * Math.PI / 12, 1);
            shooter.getWorld().spawnParticle(Particle.CLOUD, mouth.clone().add(o.clone().multiply(0.3)),
                    0, o.getX(), o.getY(), o.getZ(), 0.12);
        }
    }

    private class ChargeTrail extends Ticking {
        private final WindCharge charge;
        private final LivingEntity owner;

        ChargeTrail(WindCharge charge, LivingEntity owner) {
            this.charge = charge;
            this.owner = owner;
        }

        @Override
        boolean tick() {
            if (!charge.isValid()) return false;
            if (age > 100) {
                charge.remove();
                return false;
            }
            Location from = charge.getLocation();
            from.getNearbyLivingEntities(40).stream()
                    .filter(t -> t != owner && isMob(t) && owner.hasLineOfSight(t))
                    .min(Comparator.comparingDouble(t -> t.getLocation().distanceSquared(from)))
                    .ifPresent(t -> {
                        Vector aim = t.getBoundingBox().getCenter().subtract(from.toVector());
                        if (aim.lengthSquared() > 0.01) charge.setVelocity(aim.normalize().multiply(1.2));
                    });
            Vector vel = charge.getVelocity();
            if (vel.lengthSquared() < 0.01) return true;
            Vector[] b = basis(vel);
            for (int step = 0; step < 5; step++) {
                Location mid = from.clone().subtract(vel.clone().multiply(1 - step / 5.0));
                double angle = (age + step / 5.0) * 1.1;
                dust(mid.clone().add(around(b, angle, 0.55)), 0x46F0DC, 0xFFFFFF, 1.1f);
                dust(mid.clone().add(around(b, angle + Math.PI, 0.55)), 0x3C9CFF, 0xC8F6FF, 1.1f);
                if (step == 0) from.getWorld().spawnParticle(Particle.END_ROD, mid, 1, 0, 0, 0, 0);
            }
            if (age % 4 == 0) from.getWorld().spawnParticle(Particle.SMALL_GUST, from, 1);
            return true;
        }

        @Override
        void end() {
            windShots.remove(charge.getUniqueId());
        }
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
        if (e.getCause() != EntityDamageEvent.DamageCause.ENTITY_ATTACK) return;
        if (!(e.getDamager() instanceof Player p) || !(e.getEntity() instanceof LivingEntity target)) return;
        ItemStack held = p.getInventory().getItemInMainHand();
        if (is(held, "sword")) {
            int hits = swordHits.merge(p.getUniqueId(), 1, Integer::sum);
            p.sendActionBar(Component.text("Rose bind " + ((hits - 1) % 30 + 1) + "/30", NamedTextColor.RED));
            target.getWorld().spawnParticle(Particle.CHERRY_LEAVES, target.getLocation().add(0, 1, 0), 30, 0.5, 0.5, 0.5);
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
        }
    }

    private void fullBloom(Player p) {
        Location at = p.getLocation().add(0, 1, 0);
        p.getWorld().spawnParticle(Particle.SPORE_BLOSSOM_AIR, at, 300, 3, 1, 3);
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
            if (age % 5 == 0) {
                victim.getWorld().spawnParticle(Particle.CHERRY_LEAVES, at.clone().add(0, height, 0), 6, radius, 0.2, radius);
            }
            return true;
        }

        @Override
        void end() {
            Location mid = victim.getLocation().add(0, height / 2, 0);
            mid.getWorld().spawnParticle(Particle.BLOCK, mid, 60, 0.5, 0.6, 0.5, Material.RED_CONCRETE.createBlockData());
            mid.getWorld().spawnParticle(Particle.CHERRY_LEAVES, mid, 60, 0.8, 0.8, 0.8);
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

    // ================= charged deck =================
    @EventHandler(ignoreCancelled = true)
    public void onThrow(ProjectileLaunchEvent e) {
        if (!(e.getEntity() instanceof Snowball ball)) return;
        ItemStack card = ball.getItem();
        if (!is(card, "cards")) return;
        ItemMeta meta = card.getItemMeta();
        CustomModelDataComponent data = meta.getCustomModelDataComponent();
        data.setFloats(List.of((float) ThreadLocalRandom.current().nextInt(1, 53)));
        meta.setCustomModelDataComponent(data);
        card.setItemMeta(meta);
        ball.setItem(card);
        running.add(new Ticking() {
            @Override
            boolean tick() {
                if (!ball.isValid()) return false;
                dust(ball.getLocation(), 0xFF19CC, 0x7A20FF, 1.2f);
                return age < 200;
            }
        });
    }

    @EventHandler(ignoreCancelled = true)
    public void onLand(ProjectileHitEvent e) {
        if (e.getEntity() instanceof WindCharge charge && windShots.remove(charge.getUniqueId())) {
            running.add(new Shockwave(charge.getLocation()));
        } else if (e.getEntity() instanceof Snowball ball && is(ball.getItem(), "cards")) {
            Firework boom = ball.getWorld().spawn(ball.getLocation(), Firework.class, f -> {
                var meta = f.getFireworkMeta();
                meta.addEffect(FireworkEffect.builder().with(FireworkEffect.Type.BALL_LARGE).withColor(Color.FUCHSIA).build());
                meta.addEffect(FireworkEffect.builder().with(FireworkEffect.Type.BURST).withColor(Color.ORANGE).build());
                meta.addEffect(FireworkEffect.builder().with(FireworkEffect.Type.BALL).withColor(Color.WHITE).build());
                f.setFireworkMeta(meta);
            });
            boom.detonate();
        }
    }
}
