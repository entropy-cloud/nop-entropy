package io.nop.dbtool.core.diff;

import io.nop.orm.model.IEntityModel;
import io.nop.orm.model.OrmModel;
import io.nop.xlang.xdsl.DslModelHelper;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertNotNull;

public class TempMallPairingDiagTest {
    @Test
    public void diag() {
        OrmModel oldM = (OrmModel) DslModelHelper.loadDslModel(
            new io.nop.core.resource.impl.FileResource(new File("/tmp/mall-old.orm.xml")));
        OrmModel newM = (OrmModel) DslModelHelper.loadDslModel(
            new io.nop.core.resource.impl.FileResource(new File("/tmp/mall-new.orm.xml")));
        System.out.println("oldEntities=" + oldM.getEntityModels().size() + " newEntities=" + newM.getEntityModels().size());
        IEntityModel oe = null;
        IEntityModel ne = null;
        for (IEntityModel e : oldM.getEntityModels()) {
            if (e.getShortName().equals("LitemallAd")) oe = e;
        }
        for (IEntityModel e : newM.getEntityModels()) {
            if (e.getShortName().equals("LitemallAd")) ne = e;
        }
        assertNotNull(oe);
        assertNotNull(ne);
        System.out.println("tableName old=" + oe.getTableName() + " new=" + ne.getTableName());
        System.out.println("oldCols=" + oe.getColumns().size() + " newCols=" + ne.getColumns().size());
        List<io.nop.orm.model.IColumnModel> oc = new ArrayList<>(oe.getColumns());
        List<io.nop.orm.model.IColumnModel> nc = new ArrayList<>(ne.getColumns());
        ColumnPairingResult r = ColumnRenamePairing.pair(oc, nc);
        System.out.println("renames=" + r.getRenames().size() + " added=" + r.getAdded().size()
            + " dropped=" + r.getDropped().size() + " altered=" + r.getAltered().size()
            + " propIdSetChanged=" + r.isPropIdSetChanged() + " mass=" + r.isSuspiciousMassRename()
            + " diags=" + r.getDiagnostics());
        System.out.println("old propIds=" + oc.stream().map(c -> String.valueOf(c.getPropId())).reduce((a, b) -> a + "," + b).orElse(""));
        System.out.println("new propIds=" + nc.stream().map(c -> String.valueOf(c.getPropId())).reduce((a, b) -> a + "," + b).orElse(""));
    }
}
