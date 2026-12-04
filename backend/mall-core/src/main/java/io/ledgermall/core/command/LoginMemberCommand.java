package io.ledgermall.core.command;

import io.ledgermall.core.model.MallChannel;

/**
 * Command to authenticate a mall member via mobile and raw password.
 */
public record LoginMemberCommand(String mobile, String rawPassword, MallChannel loginChannel) {}
