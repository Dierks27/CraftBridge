package com.dierks.craftbridge.link;

import com.dierks.craftbridge.api.CraftBridgeJei;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The registrations other plugins make through {@link CraftBridgeJei}, without a server. */
class JeiRegistrationsTest {

    /** A plugin that has a name and can be switched off; nothing else is asked of it here. */
    private static Plugin plugin(String name, AtomicBoolean enabled) {
        return (Plugin) Proxy.newProxyInstance(Plugin.class.getClassLoader(), new Class<?>[]{Plugin.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getName" -> name;
                    case "isEnabled" -> enabled.get();
                    case "hashCode" -> name.hashCode();
                    case "equals" -> proxy == args[0];
                    case "toString" -> name;
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private static final NamespacedKey FOOD = new NamespacedKey("homecraftmanagement", "food");
    private static final NamespacedKey BROWNIE = new NamespacedKey("homecraftmanagement", "brownie");

    @Test
    void identityKeysAreKeptPerPluginAndReplacedByALaterCall() {
        JeiRegistrations registrations = new JeiRegistrations();
        Plugin hcm = plugin("HomeCraftManagement", new AtomicBoolean(true));
        Plugin other = plugin("Other", new AtomicBoolean(true));
        registrations.registerIdentity(hcm, List.of(FOOD, FOOD));
        registrations.registerIdentity(other, List.of(new NamespacedKey("other", "id")));
        assertEquals(List.of("homecraftmanagement:food", "other:id"), registrations.identityKeys());
        registrations.registerIdentity(hcm, List.of(new NamespacedKey("homecraftmanagement", "crop")));
        assertEquals(List.of("homecraftmanagement:crop", "other:id"), registrations.identityKeys());
        registrations.registerIdentity(other, List.of());
        assertEquals(List.of("homecraftmanagement:crop"), registrations.identityKeys());
    }

    @Test
    void aDisabledPluginsRegistrationsAreNotRead() {
        JeiRegistrations registrations = new JeiRegistrations();
        AtomicBoolean enabled = new AtomicBoolean(true);
        Plugin hcm = plugin("HomeCraftManagement", enabled);
        registrations.registerIdentity(hcm, List.of(FOOD));
        registrations.registerItems(hcm, player -> List.of());
        registrations.describeRecipe(hcm, BROWNIE, List.of(List.of(), List.of(), List.of()));
        assertEquals(1, registrations.itemFunctions().size());
        assertNotNull(registrations.described(BROWNIE));
        assertEquals(3, registrations.described(BROWNIE).slots().size());

        enabled.set(false);
        assertEquals(List.of(), registrations.identityKeys());
        assertTrue(registrations.itemFunctions().isEmpty());
        assertNull(registrations.described(BROWNIE));

        enabled.set(true); // it came back (a plugin manager reloaded it) and registers again
        assertEquals(List.of("homecraftmanagement:food"), registrations.identityKeys());
    }

    @Test
    void registrationsAreRemovedWithNull() {
        JeiRegistrations registrations = new JeiRegistrations();
        Plugin hcm = plugin("HomeCraftManagement", new AtomicBoolean(true));
        registrations.registerItems(hcm, player -> List.of());
        registrations.registerItems(hcm, null);
        assertTrue(registrations.itemFunctions().isEmpty());
        registrations.describeRecipe(hcm, BROWNIE, List.of(List.of()));
        registrations.describeRecipe(hcm, BROWNIE, null);
        assertNull(registrations.described(BROWNIE));
    }

    @Test
    void aDescriptionLargerThanARecipeCanBeIsRefused() {
        JeiRegistrations registrations = new JeiRegistrations();
        Plugin hcm = plugin("HomeCraftManagement", new AtomicBoolean(true));
        List<Collection<ItemStack>> tenSlots = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            tenSlots.add(List.of());
        }
        assertThrows(IllegalArgumentException.class, () -> registrations.describeRecipe(hcm, BROWNIE, tenSlots));
        List<ItemStack> tooMany = new ArrayList<>();
        for (int i = 0; i < LinkProtocol.MAX_SLOT_CHOICES + 1; i++) {
            tooMany.add(null);
        }
        assertThrows(IllegalArgumentException.class,
                () -> registrations.describeRecipe(hcm, BROWNIE, List.of(tooMany)));
        assertNull(registrations.described(BROWNIE), "a refused description changes nothing");
        assertThrows(NullPointerException.class, () -> registrations.registerIdentity(null, List.of(FOOD)));
    }

    @Test
    void requestRefreshRunsWhateverTheLinkHookedUpAndNothingWhenItIsOff() {
        JeiRegistrations registrations = new JeiRegistrations();
        registrations.requestRefresh(); // the link is off: nothing to do, nothing thrown
        AtomicInteger refreshes = new AtomicInteger();
        registrations.onRefresh(refreshes::incrementAndGet);
        registrations.requestRefresh();
        assertEquals(1, refreshes.get());
        registrations.onRefresh(null);
        registrations.requestRefresh();
        assertEquals(1, refreshes.get());
    }

    @Test
    void theApiCanBeCalledByReflectionWithJdkAndBukkitTypesOnly() throws ReflectiveOperationException {
        // What a plugin with no compile dependency on CraftBridge does (HomeCraftManagement).
        Class<?> api = Class.forName("com.dierks.craftbridge.api.CraftBridgeJei");
        Object service = new JeiRegistrations();
        Plugin hcm = plugin("HomeCraftManagement", new AtomicBoolean(true));
        api.getMethod("registerIdentity", Plugin.class, Collection.class).invoke(service, hcm, List.of(FOOD));
        Function<Player, Collection<ItemStack>> items = player -> List.of();
        api.getMethod("registerItems", Plugin.class, Function.class).invoke(service, hcm, items);
        api.getMethod("describeRecipe", Plugin.class, NamespacedKey.class, List.class)
                .invoke(service, hcm, BROWNIE, List.of(List.of()));
        api.getMethod("requestRefresh").invoke(service);
        assertEquals(1, api.getField("API_VERSION").getInt(null));
        for (Method method : api.getMethods()) {
            if (Modifier.isStatic(method.getModifiers())) {
                continue;
            }
            for (Class<?> type : method.getParameterTypes()) {
                String name = type.getName();
                assertTrue(name.startsWith("java.") || name.startsWith("org.bukkit."),
                        method.getName() + " takes " + name);
            }
        }
        assertEquals(List.of("homecraftmanagement:food"), ((JeiRegistrations) service).identityKeys());
    }
}
