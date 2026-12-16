package com.nexus.aiops.mcp.mysql.security;

import net.sf.jsqlparser.expression.Function;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.Statements;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.util.deparser.ExpressionDeParser;
import net.sf.jsqlparser.util.deparser.SelectDeParser;
import org.springframework.stereotype.Component;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Strict JSqlParser AST read-only SQL security validator.
 * Rejects stacked statements, any non-SELECT DML/DDL, INTO OUTFILE/DUMPFILE,
 * and dangerous functions (SLEEP, BENCHMARK, LOAD_FILE, GET_LOCK).
 */
@Component
public class SqlAstSecurityValidator {

    private static final Pattern SAFE_IDENTIFIER = Pattern.compile("^[a-zA-Z0-9_]{1,64}$");
    private static final Set<String> FORBIDDEN_FUNCTIONS = Set.of(
            "SLEEP", "BENCHMARK", "LOAD_FILE", "GET_LOCK", "RELEASE_LOCK", "SYS_EXEC", "SYS_EVAL"
    );

    public String validateReadOnlySelect(String rawSql) {
        if (rawSql == null || rawSql.isBlank()) {
            throw new IllegalArgumentException("SQL statement must not be blank");
        }
        String trimmed = rawSql.trim();
        if (trimmed.endsWith(";")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1).trim();
        }

        String upper = trimmed.toUpperCase(Locale.ROOT);
        if (upper.contains("INTO OUTFILE") || upper.contains("INTO DUMPFILE") || upper.contains("FOR UPDATE")) {
            throw new SecurityException("Forbidden SQL clause detected (OUTFILE/DUMPFILE/FOR UPDATE)");
        }

        Statements statements;
        try {
            statements = CCJSqlParserUtil.parseStatements(trimmed);
        } catch (Exception e) {
            throw new SecurityException("SQL failed AST parsing and was rejected: " + e.getMessage(), e);
        }

        if (statements.getStatements().size() != 1) {
            throw new SecurityException("Multi-statement SQL is strictly prohibited");
        }

        Statement stmt = statements.getStatements().get(0);
        if (!(stmt instanceof Select select)) {
            throw new SecurityException("Only single SELECT statements are allowed for EXPLAIN; rejected: "
                    + stmt.getClass().getSimpleName());
        }

        if (select instanceof PlainSelect plainSelect && plainSelect.getIntoTables() != null && !plainSelect.getIntoTables().isEmpty()) {
            throw new SecurityException("SELECT INTO is strictly prohibited");
        }

        inspectFunctionsRecursively(select);
        return trimmed;
    }

    public String validateIdentifier(String identifier, String label) {
        if (identifier == null || !SAFE_IDENTIFIER.matcher(identifier).matches()) {
            throw new SecurityException("Unsafe SQL identifier rejected for " + label + ": " + identifier);
        }
        return identifier;
    }

    private void inspectFunctionsRecursively(Select select) {
        ExpressionDeParser exprChecker = new ExpressionDeParser() {
            @Override
            public <S> StringBuilder visit(Function function, S context) {
                String fnName = function.getName();
                if (fnName != null && FORBIDDEN_FUNCTIONS.contains(fnName.toUpperCase(Locale.ROOT))) {
                    throw new SecurityException("Forbidden SQL function detected in AST: " + fnName);
                }
                return super.visit(function, context);
            }
        };
        SelectDeParser selectDeParser = new SelectDeParser(exprChecker, new StringBuilder());
        exprChecker.setSelectVisitor(selectDeParser);
        exprChecker.setBuffer(new StringBuilder());
        select.accept(selectDeParser, null);
    }
}
