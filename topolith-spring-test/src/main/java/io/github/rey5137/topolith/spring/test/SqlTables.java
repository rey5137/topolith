package io.github.rey5137.topolith.spring.test;

import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

import io.github.rey5137.topolith.core.internal.TableOwnership.Name;
import io.github.rey5137.topolith.core.internal.TableOwnership.Naming;
import net.sf.jsqlparser.JSQLParserException;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.SetStatement;
import net.sf.jsqlparser.statement.delete.Delete;
import net.sf.jsqlparser.statement.insert.Insert;
import net.sf.jsqlparser.statement.merge.Merge;
import net.sf.jsqlparser.statement.select.FromItem;
import net.sf.jsqlparser.statement.select.ParenthesedSelect;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.SelectVisitor;
import net.sf.jsqlparser.statement.select.SetOperationList;
import net.sf.jsqlparser.statement.select.WithItem;
import net.sf.jsqlparser.statement.update.Update;
import net.sf.jsqlparser.util.TablesNamesFinder;

final class SqlTables extends TablesNamesFinder<Void> {
    private final Set<Name> names;
    private final Naming naming;
    private Set<String> aliases = Set.of();
    private Table updateAlias;

    private SqlTables(Set<Name> names, Naming naming) {
        this.names = names;
        this.naming = naming;
    }

    static Collection<Name> read(String sql, Naming naming) throws JSQLParserException {
        var tables = new LinkedHashSet<Name>();
        for (var statement : CCJSqlParserUtil.parseStatements(sql)) {
            if (statement instanceof SetStatement) continue;
            new SqlTables(tables, naming).getTables(statement);
        }
        return List.copyOf(tables);
    }

    private Void scope(List<WithItem<?>> with, Supplier<Void> visit) {
        if (with == null || with.isEmpty()) return visit.get();
        Set<String> outer = aliases;
        aliases = new HashSet<>(outer);
        if (with.stream().anyMatch(WithItem::isRecursive)) {
            with.forEach(item -> aliases.add(aliasName(item.getAliasName())));
        }
        try {
            return visit.get();
        } finally {
            aliases = outer;
        }
    }

    private String aliasName(String name) {
        return naming.identify("", new Name("", "", name)).table();
    }

    private void record(Table table) {
        names.add(new Name(table.getCatalogName(), table.getSchemaName(), table.getName()));
    }

    @Override public <S> Void visit(Table table, S context) {
        if (table != updateAlias && (table.getCatalogName() != null || table.getSchemaName() != null
                || !aliases.contains(aliasName(table.getName())))) {
            record(table);
        }
        return super.visit(table, context);
    }

    @Override public <S> Void visit(WithItem<?> item, S context) {
        // A nonrecursive name enters scope after its definition, where it may name a real table.
        super.visit(item, context);
        aliases.add(aliasName(item.getAliasName()));
        return null;
    }

    @Override public <S> Void visit(Select select, S context) {
        // The statement visitor otherwise visits WITH items before dispatching to the concrete select.
        return select.accept((SelectVisitor<Void>) this, context);
    }

    @Override public <S> Void visit(PlainSelect select, S context) {
        return scope(select.getWithItemsList(), () -> super.visit(select, context));
    }

    @Override public <S> Void visit(ParenthesedSelect select, S context) {
        return scope(select.getWithItemsList(), () -> super.visit(select, context));
    }

    @Override public <S> Void visit(SetOperationList select, S context) {
        return scope(select.getWithItemsList(), () -> super.visit(select, context));
    }

    @Override public <S> Void visit(Insert insert, S context) {
        record(insert.getTable());
        return scope(insert.getWithItemsList(), () -> super.visit(insert, context));
    }

    @Override public <S> Void visit(Update update, S context) {
        Table target = update.getTable();
        if (!isAliasTarget(update, target)) {
            record(target);
            return scope(update.getWithItemsList(), () -> super.visit(update, context));
        }
        Table previous = updateAlias;
        updateAlias = target;
        try {
            return scope(update.getWithItemsList(), () -> super.visit(update, context));
        } finally {
            updateAlias = previous;
        }
    }

    private boolean isAliasTarget(Update update, Table target) {
        if (target.getCatalogName() != null || target.getSchemaName() != null || target.getAlias() != null) {
            return false;
        }
        String name = aliasName(target.getName());
        return update.isTargetTableAlias() || hasAlias(update.getFromItem(), name) || update.getJoins() != null
                && update.getJoins().stream().anyMatch(join -> hasAlias(join.getRightItem(), name));
    }

    private boolean hasAlias(FromItem item, String name) {
        return item != null && item.getAlias() != null && name.equals(aliasName(item.getAlias().getName()));
    }

    @Override public <S> Void visit(Delete delete, S context) {
        record(delete.getTable());
        return scope(delete.getWithItemsList(), () -> super.visit(delete, context));
    }

    @Override public <S> Void visit(Merge merge, S context) {
        record(merge.getTable());
        return scope(merge.getWithItemsList(), () -> super.visit(merge, context));
    }
}
