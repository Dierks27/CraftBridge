package com.dierks.craftbridge.link;

import org.bukkit.Material;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** "Any wool" reads the same to a client however the server's tag happened to list the wools. */
class ChoiceOrderTest {

    @Test
    void theSameMaterialsAreListedAlikeWhateverOrderTheyComeIn() {
        List<Material> once = JeiDisplays.inOrder(List.of(Material.RED_WOOL, Material.WHITE_WOOL, Material.BLUE_WOOL));
        List<Material> again = JeiDisplays.inOrder(Arrays.asList(Material.BLUE_WOOL, null, Material.RED_WOOL, Material.WHITE_WOOL));
        assertEquals(once, again);
        assertEquals(3, once.size());
    }
}
