package com.ratchetrelay.build.checkstyle;

import com.puppycrawl.tools.checkstyle.api.AbstractCheck;
import com.puppycrawl.tools.checkstyle.api.DetailAST;
import com.puppycrawl.tools.checkstyle.api.TokenTypes;

/**
 * No {@code var}: every local variable, lambda parameter, resource and pattern variable writes its
 * type.
 */
public final class NoVarCheck extends AbstractCheck {

    private static final int[] TOKENS = {
        TokenTypes.VARIABLE_DEF,
        TokenTypes.PARAMETER_DEF,
        TokenTypes.RESOURCE,
        TokenTypes.PATTERN_VARIABLE_DEF,
    };

    @Override
    public int[] getDefaultTokens() {
        return TOKENS.clone();
    }

    @Override
    public int[] getAcceptableTokens() {
        return TOKENS.clone();
    }

    @Override
    public int[] getRequiredTokens() {
        return TOKENS.clone();
    }

    @Override
    public void visitToken(DetailAST ast) {
        DetailAST type = ast.findFirstToken(TokenTypes.TYPE);

        if (type == null || type.getChildCount() != 1) {
            return;
        }

        DetailAST name = type.getFirstChild();

        if (name.getType() == TokenTypes.IDENT && "var".equals(name.getText())) {
            log(type, "no.var");
        }
    }
}
