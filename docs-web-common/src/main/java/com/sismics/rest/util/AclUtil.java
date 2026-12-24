package com.sismics.rest.util;

import com.sismics.docs.core.constant.AclType;
import com.sismics.docs.core.constant.PermType;
import com.sismics.docs.core.dao.AclDao;
import com.sismics.docs.core.dao.dto.AclDto;
import com.sismics.util.JsonUtil;

import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObjectBuilder;
import java.util.List;

/**
 * Acl utilities.
 *
 * @author bgamard
 */
public class AclUtil {
    /**
     * Add ACLs to a JSON response.
     *
     * @param json JSON
     * @param sourceId Source ID
     * @param targetIdList List of target ID
     */
    public static void addAcls(JsonObjectBuilder json, String sourceId, List<String> targetIdList) {
        AclDao aclDao = new AclDao();
        List<AclDto> aclDtoList = aclDao.getBySourceId(sourceId, AclType.USER);
        JsonArrayBuilder aclList = Json.createArrayBuilder();
        for (AclDto aclDto : aclDtoList) {
            JsonObjectBuilder aclObj = Json.createObjectBuilder()
                    .add("perm", aclDto.getPerm().name())
                    .add("id", aclDto.getTargetId())
                    .add("name", JsonUtil.nullable(aclDto.getTargetName()))
                    .add("type", aclDto.getTargetType());
            if (aclDto.getShareAllowExport() != null) {
                aclObj.add("allow_export", aclDto.getShareAllowExport());
                aclObj.add("allow_upload", Boolean.TRUE.equals(aclDto.getShareAllowUpload()));
                aclObj.add("upload_only", Boolean.TRUE.equals(aclDto.getShareUploadOnly()));
                aclObj.add("require_uploader_name", Boolean.TRUE.equals(aclDto.getShareRequireUploaderName()));
                if (aclDto.getShareExpireDate() != null) {
                    aclObj.add("expire_date", aclDto.getShareExpireDate().getTime());
                    aclObj.add("expired", aclDto.getShareExpireDate().before(new java.util.Date()));
                } else {
                    aclObj.addNull("expire_date");
                    aclObj.add("expired", false);
                }
                if (aclDto.getShareMaxUploadCount() != null) {
                    aclObj.add("max_upload_count", aclDto.getShareMaxUploadCount());
                } else {
                    aclObj.addNull("max_upload_count");
                }
            }
            aclList.add(aclObj);
        }
        json.add("acls", aclList)
                .add("writable", aclDao.checkPermission(sourceId, PermType.WRITE, targetIdList));
    }
}
