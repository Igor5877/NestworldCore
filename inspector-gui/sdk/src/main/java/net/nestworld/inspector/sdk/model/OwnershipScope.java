package net.nestworld.inspector.sdk.model;

/** Ownership scopes (INS-023). Undefined ownership = no private data. A simulation region is never an owner. */
public enum OwnershipScope { SELF, OWNED_BLOCKS, OWNED_CLAIMS, TEAM, ISLAND, REGION, DIMENSION, SERVER }
