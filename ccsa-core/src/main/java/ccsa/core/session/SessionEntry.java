package ccsa.core.session;

import ccsa.core.model.Entry;

/**
 * One entry of an assembled session.
 *
 * @param entry the parsed entry
 * @param agentId the subagent this entry belongs to, or null for the main agent
 * @param onMainChain true when the entry is on the main chain
 * @param forkPoint true when the entry has more than one non-sidechain child on the main agent
 * @param promptUuid the uuid of the nearest preceding user prompt on the parent chain (the entry
 *     itself for a prompt), or null
 */
public record SessionEntry(
    Entry entry, String agentId, boolean onMainChain, boolean forkPoint, String promptUuid) {}
