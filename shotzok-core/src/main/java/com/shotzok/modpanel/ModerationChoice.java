package com.shotzok.modpanel;

import com.shotzok.modpanel.ModPanelHolder.PunishmentType;

/** The exact selection shown on the confirmation screen, bound to a catalogue revision. */
public record ModerationChoice(PunishmentType type, String template, String reason, String revision) {
    public boolean custom() { return template == null; }
}
