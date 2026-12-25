package net.nestworld.inspector.sdk.model;

/** Why a provider's session changed (all of them drop cached data). */
public enum SessionChange { JOINED, LEFT, SERVER_CHANGED, WORLD_CHANGED, PERMISSIONS_CHANGED, RECONNECTED }
