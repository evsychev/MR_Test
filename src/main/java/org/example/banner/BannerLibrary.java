package org.example.banner;

import java.util.List;
import java.util.concurrent.CompletableFuture;

/** Saved banners belonging to the signed-in profile, including other rooms. */
public interface BannerLibrary {
    record Saved(String space, String tile, String id, String payload, double x, double y, double z) {}

    CompletableFuture<List<Saved>> listSaved();
    CompletableFuture<Void> deleteOne(Saved banner);
    CompletableFuture<Void> deleteAll();
}
