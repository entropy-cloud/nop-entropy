package io.nop.code.service.adapter;

import io.nop.code.core.model.CodeSymbol;
import io.nop.code.dao.entity.NopCodeFile;
import io.nop.code.dao.entity.NopCodeSymbol;
import io.nop.code.core.util.DigestHelper;
import io.nop.core.resource.IResource;
import io.nop.dao.api.IDaoProvider;
import io.nop.dao.api.IEntityDao;
import io.nop.orm.IOrmSession;
import io.nop.orm.IOrmTemplate;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 模型符号落库（WI4）：合成 NopCodeFile（language=MODEL，确定性 fileId）+
 * 符号树落 NopCodeSymbol（saveReplacingExisting 惯例）。确定性 id 规则：
 * fileId = sha256(indexId:filePath) 前 36 位；symbolId = sha256(indexId:filePath:qualifiedName)
 * 前 36 位——二次全量索引幂等。
 */
public class NopCodeModelSymbolStore {

    private final IDaoProvider daoProvider;
    private final IOrmTemplate ormTemplate;

    public NopCodeModelSymbolStore(IDaoProvider daoProvider, IOrmTemplate ormTemplate) {
        this.daoProvider = daoProvider;
        this.ormTemplate = ormTemplate;
    }

    public static String modelFileId(String indexId, String filePath) {
        return DigestHelper.sha256Hex((indexId + ":" + filePath).getBytes(java.nio.charset.StandardCharsets.UTF_8)).substring(0, 36);
    }

    public static String symbolId(String indexId, String filePath, String qualifiedName) {
        return DigestHelper.sha256Hex((indexId + ":" + filePath + ":" + qualifiedName).getBytes(java.nio.charset.StandardCharsets.UTF_8)).substring(0, 36);
    }

    public void persist(String indexId, IResource resource, List<CodeSymbol> symbols) {
        String filePath = resource.getPath();
        String fileId = modelFileId(indexId, filePath);

        ormTemplate.runInSession(session -> {
            IEntityDao<NopCodeFile> fileDao = daoProvider.daoFor(NopCodeFile.class);
            NopCodeFile file = fileDao.getEntityById(fileId);
            if (file == null) {
                file = (NopCodeFile) ormTemplate.newEntity(NopCodeFile.class.getName());
                file.setId(fileId);
                file.setIndexId(indexId);
                file.setFilePath(filePath);
                file.setLanguage("MODEL");
                fileDao.saveEntity(file);
            }

            // qualifiedName → symbolId 映射，解析适配器填的 parentId（父 qualifiedName 引用）
            Map<String, String> idByQn = new HashMap<>();
            for (CodeSymbol symbol : symbols) {
                if (symbol.getQualifiedName() != null)
                    idByQn.put(symbol.getQualifiedName(), symbolId(indexId, filePath, symbol.getQualifiedName()));
            }

            IEntityDao<NopCodeSymbol> symDao = daoProvider.daoFor(NopCodeSymbol.class);
            for (CodeSymbol symbol : symbols) {
                String symId = symbolId(indexId, filePath, symbol.getQualifiedName());
                NopCodeSymbol entity = (NopCodeSymbol) ormTemplate.newEntity(NopCodeSymbol.class.getName());
                entity.setId(symId);
                entity.setIndexId(indexId);
                entity.setFileId(fileId);
                entity.setKind(symbol.getKind() != null ? symbol.getKind().name() : null);
                entity.setName(symbol.getName());
                entity.setQualifiedName(symbol.getQualifiedName());
                String pid = symbol.getParentId();
                if (pid != null)
                    entity.setParentId(idByQn.getOrDefault(pid, null));
                entity.setFieldType(symbol.getFieldType());
                entity.setSignature(symbol.getSignature());
                entity.setDocumentation(symbol.getDocumentation());
                entity.setFilePath(filePath);
                entity.setLanguage("MODEL");
                saveReplacingExisting(symDao, entity);
            }
            session.flush();
            return null;
        });
    }

    private void saveReplacingExisting(IEntityDao<NopCodeSymbol> dao, NopCodeSymbol entity) {
        // 幂等替换：先删旧行再插入（确定性 id 保证二次全量索引不产生重复）
        NopCodeSymbol old = dao.getEntityById(entity.getId());
        if (old != null)
            dao.deleteEntity(old);
        dao.saveEntity(entity);
    }
}
