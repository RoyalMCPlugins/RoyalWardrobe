package com.willfp.libreforge;

/** Stand-in with the members the wardrobe reads from the real class (2026.51). */
public class SimpleProvidedHolder implements ProvidedHolder {

    private final Holder holder;

    public SimpleProvidedHolder(Holder holder) {
        this.holder = holder;
    }

    @Override
    public Holder getHolder() {
        return holder;
    }
}
