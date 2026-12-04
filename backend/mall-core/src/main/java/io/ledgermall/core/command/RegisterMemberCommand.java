package io.ledgermall.core.command;

import io.ledgermall.core.model.MallChannel;

/**
 * Command to register a new mall member with mobile and raw password.
 */
public record RegisterMemberCommand(String mobile, String rawPassword, String nickname, MallChannel registerChannel) {}
