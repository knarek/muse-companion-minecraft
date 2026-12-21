package com.koshnarek.musecompanion;

import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.Property;

/**
 * Optional companion skin: a Mojang-signed "textures" property from
 * config/musecompanion.properties (skin.value + skin.signature).
 *
 * There is no embedded default skin. If either value is empty, the
 * GameProfile gets no texture and clients show the default Minecraft
 * skin. To use a custom skin, generate a signed textures property for
 * your skin PNG with a service such as MineSkin and paste both values
 * into the config. The value/signature are public texture data, not a
 * secret.
 */
public final class SkinTexture {
    private SkinTexture() {
    }

    public static void apply(GameProfile profile, CompanionConfig config) {
        String value = config.skinValue;
        String signature = config.skinSignature;
        if (value != null && !value.isBlank()
                && signature != null && !signature.isBlank()) {
            profile.getProperties().put("textures",
                    new Property("textures", value, signature));
        }
    }
}
