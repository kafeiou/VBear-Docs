package com.sismics.docs.rest.resource;

import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.text.MessageFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.apache.commons.lang3.StringUtils;
import org.glassfish.jersey.media.multipart.FormDataBodyPart;
import org.glassfish.jersey.media.multipart.FormDataParam;

import com.google.common.base.Strings;
import com.google.common.collect.Lists;
import com.google.common.io.ByteStreams;
import com.sismics.docs.core.constant.AuditLogType;
import com.sismics.docs.core.constant.PermType;
import com.sismics.docs.core.dao.AclDao;
import com.sismics.docs.core.dao.DocumentDao;
import com.sismics.docs.core.dao.FileDao;
import com.sismics.docs.core.dao.GroupDao;
import com.sismics.docs.core.dao.RouteStepDao;
import com.sismics.docs.core.dao.UserDao;
import com.sismics.docs.core.dao.criteria.GroupCriteria;
import com.sismics.docs.core.dao.dto.DocumentDto;
import com.sismics.docs.core.dao.dto.GroupDto;
import com.sismics.docs.core.dao.dto.RouteStepDto;
import com.sismics.docs.core.event.DocumentUpdatedAsyncEvent;
import com.sismics.docs.core.event.FileDeletedAsyncEvent;
import com.sismics.docs.core.event.FileUpdatedAsyncEvent;
import com.sismics.docs.core.model.context.AppContext;
import com.sismics.docs.core.model.jpa.Document;
import com.sismics.docs.core.model.jpa.File;
import com.sismics.docs.core.model.jpa.User;
import com.sismics.docs.core.util.ConfigUtil;
import com.sismics.docs.core.util.DirectoryUtil;
import com.sismics.docs.core.util.PdfUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.sismics.docs.core.util.EncryptionUtil;
import com.sismics.docs.core.util.FileUtil;
import com.sismics.docs.rest.constant.BaseFunction;
import com.sismics.rest.exception.ClientException;
import com.sismics.rest.exception.ForbiddenClientException;
import com.sismics.rest.exception.ServerException;
import com.sismics.rest.util.RestUtil;
import com.sismics.rest.util.ValidationUtil;
import com.sismics.util.HttpUtil;
import com.sismics.util.JsonUtil;
import com.sismics.util.context.ThreadLocalContext;
import com.sismics.util.mime.MimeType;

import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObjectBuilder;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.FormParam;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;
import jakarta.ws.rs.core.StreamingOutput;

/**
 * File REST resources.
 * 
 * @author bgamard
 */
@Path("/file")
public class FileResource extends BaseResource {
    private static final Logger log = LoggerFactory.getLogger(FileResource.class);
    /**
     * Add a file (with or without a document).
     *
     * @api {put} /file Add a file
     * @apiDescription A file can be added without associated document, and will go in a temporary storage waiting for one.
     * This resource accepts only multipart/form-data.
     * @apiName PutFile
     * @apiGroup File
     * @apiParam {String} [id] Document ID
     * @apiParam {String} [previousFileId] ID of the file to replace by this new version
     * @apiParam {String} file File data
     * @apiSuccess {String} status Status OK
     * @apiSuccess {String} id File ID
     * @apiSuccess {Number} size File size (in bytes)
     * @apiError (client) ForbiddenError Access denied
     * @apiError (client) ValidationError Validation error
     * @apiError (client) NotFound Document not found
     * @apiError (server) StreamError Error reading the input file
     * @apiError (server) ErrorGuessMime Error guessing mime type
     * @apiError (client) QuotaReached Quota limit reached
     * @apiError (server) FileError Error adding a file
     * @apiPermission user
     * @apiVersion 1.5.0
     *
     * @param documentId Document ID
     * @param fileBodyPart File to add
     * @return Response
     */
    @PUT
    @Consumes("multipart/form-data")
    public Response add(
            @FormDataParam("id") String documentId,
            @FormDataParam("previousFileId") String previousFileId,
            @FormDataParam("silent") Boolean silent,
            @FormDataParam("file") FormDataBodyPart fileBodyPart) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        
        // Validate input data
        ValidationUtil.validateRequired(fileBodyPart, "file");
        if (Strings.isNullOrEmpty(previousFileId)) {
            previousFileId = null;
        }

        // Get the document
        DocumentDto documentDto = null;
        boolean uploadedViaStepAllowance = false;
        if (Strings.isNullOrEmpty(documentId)) {
            documentId = null;
        } else {
            DocumentDao documentDao = new DocumentDao();
            List<String> targetIdList = getTargetIdList(null);
            documentDto = documentDao.getDocument(documentId, PermType.WRITE, targetIdList);
            if (documentDto == null) {
                // Allow step-scoped file upload when the caller is the target of any active allow_upload step
                // (including parallel countersign batches), an authorized workflow-scoped delegate, or a workflow manager
                List<RouteStepDto> currentSteps = new RouteStepDao().getCurrentSteps(documentId);
                for (RouteStepDto currentStep : currentSteps) {
                    if (currentStep.isAllowUpload()) {
                        if (targetIdList.contains(currentStep.getTargetId())) {
                            documentDto = documentDao.getDocument(documentId, PermType.READ, targetIdList);
                            uploadedViaStepAllowance = documentDto != null;
                            break;
                        } else if (canManageWorkflows()) {
                            documentDto = documentDao.getDocumentByIdWithoutAcl(documentId);
                            uploadedViaStepAllowance = documentDto != null;
                            break;
                        }
                    }
                }
                if (documentDto == null && new com.sismics.docs.core.service.WorkflowDelegationService()
                        .hasActiveDelegatedAllowUploadStep(
                                principal.getId(), targetIdList, isCurrentRequestDelegating(), documentId, new Date())) {
                    if (previousFileId != null) {
                        throw new ForbiddenClientException();
                    }
                    documentDto = documentDao.getDocumentByIdWithoutAcl(documentId);
                    uploadedViaStepAllowance = documentDto != null;
                }
            }
            if (documentDto == null) {
                throw new NotFoundException();
            }
        }
        
        // Keep unencrypted data temporary on disk
        String name = fileBodyPart.getContentDisposition() != null ?
                URLDecoder.decode(fileBodyPart.getContentDisposition().getFileName(), StandardCharsets.UTF_8) : null;
        java.nio.file.Path unencryptedFile;
        long fileSize;
        try {
            unencryptedFile = AppContext.getInstance().getFileService().createTemporaryFile(name);
            Files.copy(fileBodyPart.getValueAs(InputStream.class), unencryptedFile, StandardCopyOption.REPLACE_EXISTING);
            fileSize = Files.size(unencryptedFile);
        } catch (IOException e) {
            throw new ServerException("StreamError", "Error reading the input file", e);
        }

        try {
            String defaultLanguage = null;
            try {
                defaultLanguage = ConfigUtil.getConfigStringValue(com.sismics.docs.core.constant.ConfigType.DEFAULT_LANGUAGE);
            } catch (IllegalStateException ignored) {
            }
            String fileId = FileUtil.createFile(name, previousFileId, unencryptedFile, fileSize, documentDto == null ?
                    defaultLanguage : documentDto.getLanguage(), principal.getId(), documentId);
            if (documentId != null && !uploadedViaStepAllowance) {
                new DocumentDao().clearWorkflowOnly(documentId);
            }

            // Always return OK
            if (Boolean.TRUE.equals(silent) && isDirectAdminMaintenanceEnabled() && fileId != null) {
                com.sismics.util.context.ThreadLocalContext.get().getEntityManager()
                        .createNativeQuery("delete from T_AUDIT_LOG where LOG_IDENTITY_C = :fid and LOG_CLASSENTITY_C = 'File'")
                        .setParameter("fid", fileId)
                        .executeUpdate();
            }
            JsonObjectBuilder response = Json.createObjectBuilder()
                    .add("status", "ok")
                    .add("id", fileId)
                    .add("size", fileSize);
            return Response.ok().entity(response.build()).build();
        } catch (IOException e) {
          //throw new ClientException(e.getMessage(), e.getMessage(), e);
          JsonObjectBuilder response = Json.createObjectBuilder()
          .add("status", "FileError")
          .add("type", e.getMessage())
          .add("message", e.getMessage());
          if ("FileNameDuplicate".equals(e.getMessage())) {
              response.add("file_name", JsonUtil.nullable(name));
              response.add("duplicates", buildDuplicateFilesArray(principal.getId(), name));
          }
          return Response.status(403).entity(response.build()).build();
        } catch (Exception e) {
          //throw new ServerException("FileError", "Error adding a file", e);
          JsonObjectBuilder response = Json.createObjectBuilder()
          .add("status", "FileError")
          .add("type", "Exception")
          .add("message", "Error adding a file");
          return Response.status(403).entity(response.build()).build();
        }
    }
    
    /**
     * Attach a file to a document.
     *
     * @api {post} /file/:fileId/attach Attach a file to a document
     * @apiName PostFileAttach
     * @apiGroup File
     * @apiParam {String} fileId File ID
     * @apiParam {String} id Document ID
     * @apiSuccess {String} status Status OK
     * @apiError (client) ForbiddenError Access denied
     * @apiError (client) ValidationError Validation error
     * @apiError (client) IllegalFile File not orphan
     * @apiError (server) AttachError Error attaching file to document
     * @apiPermission user
     * @apiVersion 1.5.0
     *
     * @param id File ID
     * @return Response
     */
    @POST
    @Path("{id: [a-z0-9\\-]+}/attach")
    public Response attach(
            @PathParam("id") String id,
            @FormParam("id") String documentId) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }

        // Validate input data
        ValidationUtil.validateRequired(documentId, "documentId");
        
        // Get the current user
        UserDao userDao = new UserDao();
        User user = userDao.getById(principal.getId());
        
        // Get the document and the file
        DocumentDao documentDao = new DocumentDao();
        FileDao fileDao = new FileDao();
        File file = fileDao.getFile(id, principal.getId());
        DocumentDto documentDto = documentDao.getDocument(documentId, PermType.WRITE, getTargetIdList(null));
        if (file == null || documentDto == null) {
            throw new NotFoundException();
        }
        
        // Check that the file is orphan
        if (file.getDocumentId() != null) {
            throw new ClientException("IllegalFile", MessageFormat.format("File not orphan: {0}", id));
        }
        
        // Update the file
        if( !ConfigUtil.isFileEncrypt() ){
          if( file.getDocumentId() == null && documentId!=null){
            try{
              java.nio.file.Path oldDir = DirectoryUtil.getStorageDirectory(file);
              java.nio.file.Path filePath = oldDir.resolve(file.getName());            
              java.nio.file.Path thumbnailFilePath = oldDir.resolve(file.getName() + "_thumb");            
              java.nio.file.Path webFilePath = oldDir.resolve(file.getName() + "_web");            
              file.setDocumentId(documentId);
              java.nio.file.Path newDir = DirectoryUtil.getDocumentStorageDirectory(file);
              java.nio.file.Path filePathDest = newDir.resolve(file.getName());            
              java.nio.file.Path thumbnailFilePathDest = newDir.resolve(file.getName() + "_thumb");            
              java.nio.file.Path webFilePathDest = newDir.resolve(file.getName() + "_web");            
              if (Files.exists(filePath)) filePath.toFile().renameTo(filePathDest.toFile());
              if (Files.exists(thumbnailFilePath)) thumbnailFilePath.toFile().renameTo(thumbnailFilePathDest.toFile());
              if (Files.exists(webFilePath)) webFilePath.toFile().renameTo(webFilePathDest.toFile());
              if ( !oldDir.equals(newDir) ) {
                Files.deleteIfExists(oldDir);
              }
            }catch(Exception e){
                e.printStackTrace();
            }
          }
        }else
          file.setDocumentId(documentId);

        file.setOrder(fileDao.getByDocumentId(principal.getId(), documentId).size());
        fileDao.update(file);
        documentDao.clearWorkflowOnly(documentId);
        
        // Raise a new file updated event and document updated event (it wasn't sent during file creation)
        try {
            java.nio.file.Path storedFile = DirectoryUtil.getStorageDirectory(file).resolve(file.getName());
            java.nio.file.Path unencryptedFile = EncryptionUtil.decryptFile(storedFile, user.getPrivateKey());
            FileUtil.startProcessingFile(id);
            FileUpdatedAsyncEvent fileUpdatedAsyncEvent = new FileUpdatedAsyncEvent();
            fileUpdatedAsyncEvent.setUserId(principal.getId());
            fileUpdatedAsyncEvent.setLanguage(documentDto.getLanguage());
            fileUpdatedAsyncEvent.setFileId(file.getId());
            fileUpdatedAsyncEvent.setUnencryptedFile(unencryptedFile);
            fileUpdatedAsyncEvent.setSkipExistingThumbnails(true);
            ThreadLocalContext.get().addAsyncEvent(fileUpdatedAsyncEvent);
            
            DocumentUpdatedAsyncEvent documentUpdatedAsyncEvent = new DocumentUpdatedAsyncEvent();
            documentUpdatedAsyncEvent.setUserId(principal.getId());
            documentUpdatedAsyncEvent.setDocumentId(documentId);
            ThreadLocalContext.get().addAsyncEvent(documentUpdatedAsyncEvent);
        } catch (Exception e) {
            throw new ServerException("AttachError", "Error attaching file to document", e);
        }

        // Always return OK
        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("status", "ok");
        return Response.ok().entity(response.build()).build();
    }



    /**
     * Update a file.
     *
     * @api {post} /file/:id Update a file
     * @apiName PostFile
     * @apiGroup File
     * @apiParam {String} id File ID
     * @apiParam {String} name Name required
     * @apiParam {String} name document_id optional
     * @apiSuccess {String} status Status OK
     * @apiError (client) ForbiddenError Access denied
     * @apiError (client) ValidationError Validation error
     * @apiPermission user
     * @apiVersion 1.6.0
     *
     * @param id File ID
     * @return Response
     */
    @POST
    @Path("{id: [a-z0-9\\-]+}")
    public Response update(@PathParam("id") String id,
                           @FormParam("name") String name,
                           @FormParam("document_id") String document_id,
                           @FormParam("version_label") String versionLabel,
                           @FormParam("from_versions") Boolean fromVersions) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }

        // Get the file
        File file = findFile(id, null);
        String oldDocumentId = file.getDocumentId();
        boolean privileged = isPrivilegedUser();
        boolean hasWritePerm = true;
        if (file.getDocumentId() != null) {
            AclDao aclDao = new AclDao();
            hasWritePerm = aclDao.checkPermission(file.getDocumentId(), PermType.WRITE, getTargetIdList(null));
            if (!privileged && !hasWritePerm) {
                throw new ForbiddenClientException();
            }
        }
        String resolvedDocumentId = null;
        boolean documentIdChanged = false;
        if (document_id != null && !StringUtils.equals(document_id, file.getDocumentId())) {
            if (document_id.isEmpty()) {
                if (!Strings.isNullOrEmpty(file.getDocumentId())) {
                    resolvedDocumentId = "";
                    documentIdChanged = true;
                }
            } else {
                com.sismics.docs.core.dao.dto.DocumentDto validatedDoc =
                        new DocumentDao().getDocument(document_id, PermType.WRITE, getTargetIdList(null));
                if (validatedDoc == null) {
                    throw new ForbiddenClientException();
                }
                resolvedDocumentId = validatedDoc.getId();
                documentIdChanged = true;
            }
        }
        // Validate input data
        name = ValidationUtil.validateFileName(name, "name", 1, 200, true);
        if (name == null) {
            name = file.getName();
        }
        boolean isNameChanged = !StringUtils.equals(name, file.getName());
        if (isNameChanged && (!file.isLatestVersion() || !hasWritePerm || Boolean.TRUE.equals(fromVersions))) {
            if (!isDirectAdminMaintenanceEnabled()) {
                throw new ForbiddenClientException();
            }
        }
        if (versionLabel != null) {
            versionLabel = ValidationUtil.validateLength(versionLabel, "version_label", 0, 50, true);
            file.setVersionLabel(StringUtils.stripToNull(versionLabel));
        }

        FileDao fileDao = new FileDao();
        boolean bNameNeedToUpdate = isNameChanged || documentIdChanged;

        if (bNameNeedToUpdate && !ConfigUtil.canFileDuplicate() && !isDirectAdminMaintenanceEnabled() && file.isLatestVersion()) {
          List<File> aCheckFile = fileDao.getByUserIdFileName(file.getUserId(),StringUtils.abbreviate(name, 200));
          if(aCheckFile!=null){
            if( aCheckFile.size()==1){
                File aSingleFile = (File)aCheckFile.get(0);
              if( aSingleFile.getName().equals(name) && aSingleFile.getId().equals(id))
                bNameNeedToUpdate = false;
            }
            if(bNameNeedToUpdate){
              //throw new ClientException(e.getMessage(), e.getMessage(), e);
              JsonObjectBuilder response = Json.createObjectBuilder()
              .add("status", "FileError")
              .add("type", "FileNameDuplicate")
              .add("file_name", JsonUtil.nullable(name))
              .add("duplicates", buildDuplicateFilesArray(file.getUserId(), name))
              .add("message", "UserID="+file.getUserId()+",name="+name);
              return Response.status(403).entity(response.build()).build();
            }
          }
        }

        // file rename 
        java.nio.file.Path storageRoot = DirectoryUtil.getStorageDirectory(null).toAbsolutePath().normalize();
        if (bNameNeedToUpdate && file.getName() != null) {
            java.nio.file.Path storageDir = DirectoryUtil.getStorageDirectory(file).toAbsolutePath().normalize();
            java.nio.file.Path aOriFile = storageDir.resolve(file.getName()).normalize();
            java.nio.file.Path aOriWebFile = storageDir.resolve(file.getName() + "_web").normalize();
            java.nio.file.Path aOriThumbFile = storageDir.resolve(file.getName() + "_thumb").normalize();
            java.nio.file.Path aOriPdfFile = storageDir.resolve(file.getName() + "_pdf").normalize();
            if (!storageDir.startsWith(storageRoot)
                    || !aOriFile.startsWith(storageDir)
                    || !aOriWebFile.startsWith(storageDir)
                    || !aOriThumbFile.startsWith(storageDir)
                    || !aOriPdfFile.startsWith(storageDir)) {
                throw new ForbiddenClientException();
            }
            if (documentIdChanged) {
                file.setDocumentId(resolvedDocumentId);
            }
            java.nio.file.Path destDir = DirectoryUtil.getStorageDirectory(file).toAbsolutePath().normalize();
            java.nio.file.Path aDestFile = destDir.resolve(name).normalize();
            java.nio.file.Path aDestWebFile = destDir.resolve(name + "_web").normalize();
            java.nio.file.Path aDestThumbFile = destDir.resolve(name + "_thumb").normalize();
            java.nio.file.Path aDestPdfFile = destDir.resolve(name + "_pdf").normalize();
            if (!destDir.startsWith(storageRoot)
                    || !aDestFile.startsWith(destDir)
                    || !aDestWebFile.startsWith(destDir)
                    || !aDestThumbFile.startsWith(destDir)
                    || !aDestPdfFile.startsWith(destDir)) {
                throw new ForbiddenClientException();
            }

            aOriFile.toFile().renameTo(aDestFile.toFile());
            aOriWebFile.toFile().renameTo(aDestWebFile.toFile());
            aOriThumbFile.toFile().renameTo(aDestThumbFile.toFile());
            if (Files.exists(aOriPdfFile)) {
                aOriPdfFile.toFile().renameTo(aDestPdfFile.toFile());
            }
        } else if (documentIdChanged) {
            file.setDocumentId(resolvedDocumentId);
        }

        // Update the file
        file.setName(name);
        fileDao.update(file);

        // If an orphan file was attached to a document via POST /file/{id} and has no extracted text yet,
        // schedule a single content extraction / indexing pass (reusing existing thumbnails)
        if (Strings.isNullOrEmpty(oldDocumentId) && !Strings.isNullOrEmpty(file.getDocumentId())
                && Strings.isNullOrEmpty(file.getContent())) {
            try {
                Document targetDoc = new DocumentDao().getById(file.getDocumentId());
                User owner = new UserDao().getById(file.getUserId());
                if (targetDoc != null && owner != null && !Strings.isNullOrEmpty(file.getName())) {
                    java.nio.file.Path fileStorageDir = DirectoryUtil.getStorageDirectory(file).toAbsolutePath().normalize();
                    java.nio.file.Path storedFile = fileStorageDir.resolve(file.getName()).normalize();
                    if (!fileStorageDir.startsWith(storageRoot)
                            || !storedFile.startsWith(fileStorageDir)
                            || !storedFile.startsWith(storageRoot)) {
                        throw new ForbiddenClientException();
                    }
                    if (Files.exists(storedFile)) {
                        java.nio.file.Path unencryptedFile = EncryptionUtil.decryptFile(storedFile, owner.getPrivateKey());
                        FileUtil.startProcessingFile(file.getId());
                        FileUpdatedAsyncEvent fileUpdatedAsyncEvent = new FileUpdatedAsyncEvent();
                        fileUpdatedAsyncEvent.setUserId(principal.getId());
                        fileUpdatedAsyncEvent.setLanguage(targetDoc.getLanguage());
                        fileUpdatedAsyncEvent.setFileId(file.getId());
                        fileUpdatedAsyncEvent.setUnencryptedFile(unencryptedFile);
                        fileUpdatedAsyncEvent.setSkipExistingThumbnails(true);
                        ThreadLocalContext.get().addAsyncEvent(fileUpdatedAsyncEvent);

                        DocumentUpdatedAsyncEvent documentUpdatedAsyncEvent = new DocumentUpdatedAsyncEvent();
                        documentUpdatedAsyncEvent.setUserId(principal.getId());
                        documentUpdatedAsyncEvent.setDocumentId(file.getDocumentId());
                        ThreadLocalContext.get().addAsyncEvent(documentUpdatedAsyncEvent);
                    }
                }
            } catch (jakarta.ws.rs.WebApplicationException e) {
                throw e;
            } catch (Exception e) {
                log.warn("Failed to schedule content extraction after attaching file {} via update", file.getId(), e);
            }
        }

        // Always return OK
        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("status", "ok")
                .add("name", file.getName());
        if (privileged) {
            java.nio.file.Path storedFile = DirectoryUtil.getStorageDirectory(file)
                    .resolve(file.getName() != null ? file.getName() : file.getId());
            String relativePath = DirectoryUtil.getBaseDataDirectory().relativize(storedFile).toString().replace('\\', '/');
            response.add("storage_path", relativePath);
        }
        return Response.ok().entity(response.build()).build();
    }

    /**
     * Process a file manually.
     *
     * @api {post} /file/:id/process Process a file manually
     * @apiName PostFileProcess
     * @apiGroup File
     * @apiParam {String} id File ID
     * @apiSuccess {String} status Status OK
     * @apiError (client) ForbiddenError Access denied
     * @apiError (client) ValidationError Validation error
     * @apiError (server) ProcessingError Processing error
     * @apiPermission user
     * @apiVersion 1.6.0
     *
     * @param id File ID
     * @return Response
     */
    @POST
    @Path("{id: [a-z0-9\\-]+}/process")
    public Response process(@PathParam("id") String id) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }

        // Get the document and the file
        DocumentDao documentDao = new DocumentDao();
        FileDao fileDao = new FileDao();
        File file = fileDao.getFile(id);
        if (file == null || file.getDocumentId() == null) {
            throw new NotFoundException();
        }
        DocumentDto documentDto = documentDao.getDocument(file.getDocumentId(), PermType.WRITE, getTargetIdList(null));
        if (documentDto == null) {
            throw new NotFoundException();
        }

        // Get the creating user
        UserDao userDao = new UserDao();
        User user = userDao.getById(file.getUserId());

        // Start the processing asynchronously
        try {
            java.nio.file.Path storedFile = DirectoryUtil.getStorageDirectory(file).resolve(file.getName());
            java.nio.file.Path unencryptedFile = EncryptionUtil.decryptFile(storedFile, user.getPrivateKey());
            FileUtil.startProcessingFile(id);
            FileUpdatedAsyncEvent event = new FileUpdatedAsyncEvent();
            event.setUserId(principal.getId());
            event.setLanguage(documentDto.getLanguage());
            event.setFileId(file.getId());
            event.setUnencryptedFile(unencryptedFile);
            ThreadLocalContext.get().addAsyncEvent(event);
        } catch (Exception e) {
            throw new ServerException("ProcessingError", "Error processing this file", e);
        }

        // Always return OK
        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("status", "ok");
        return Response.ok().entity(response.build()).build();
    }
    
    /**
     * Reorder files.
     *
     * @api {post} /file/:reorder Reorder files
     * @apiName PostFileReorder
     * @apiGroup File
     * @apiParam {String} id Document ID
     * @apiParam {String[]} order List of files ID
     * @apiSuccess {String} status Status OK
     * @apiError (client) ForbiddenError Access denied
     * @apiError (client) ValidationError Validation error
     * @apiError (client) NotFound Document not found
     * @apiPermission user
     * @apiVersion 1.5.0
     *
     * @param documentId Document ID
     * @param idList List of files ID in the new order
     * @return Response
     */
    @POST
    @Path("reorder")
    public Response reorder(
            @FormParam("id") String documentId,
            @FormParam("order") List<String> idList) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        
        // Validate input data
        ValidationUtil.validateRequired(documentId, "id");
        ValidationUtil.validateRequired(idList, "order");
        
        // Get the document
        AclDao aclDao = new AclDao();
        if (!aclDao.checkPermission(documentId, PermType.WRITE, getTargetIdList(null))) {
            throw new NotFoundException();
        }
        
        // Reorder files
        FileDao fileDao = new FileDao();
        for (File file : fileDao.getByDocumentId(principal.getId(), documentId)) {
            int order = idList.lastIndexOf(file.getId());
            if (order != -1) {
                file.setOrder(order);
            }
        }

        // Raise a document updated event
        DocumentUpdatedAsyncEvent event = new DocumentUpdatedAsyncEvent();
        event.setUserId(principal.getId());
        event.setDocumentId(documentId);
        ThreadLocalContext.get().addAsyncEvent(event);
        
        // Always return OK
        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("status", "ok");
        return Response.ok().entity(response.build()).build();
    }
    
    /**
     * Returns files linked to a document or not linked to any document.
     *
     * @api {get} /file/list Get files
     * @apiName GetFileList
     * @apiGroup File
     * @apiParam {String} [id] Document ID
     * @apiParam {String} [share] Share ID
     * @apiSuccess {Object[]} files List of files
     * @apiSuccess {String} files.id ID
     * @apiSuccess {String} files.processing True if the file is currently processing
     * @apiSuccess {String} files.name File name
     * @apiSuccess {String} files.version Zero-based version number
     * @apiSuccess {String} files.mimetype MIME type
     * @apiSuccess {String} files.document_id Document ID
     * @apiSuccess {String} files.create_date Create date (timestamp)
     * @apiSuccess {String} files.size File size (in bytes)
     * @apiError (client) ForbiddenError Access denied
     * @apiError (client) NotFound Document not found
     * @apiError (server) FileError Unable to get the size of a file
     * @apiPermission none
     * @apiVersion 1.5.0
     *
     * @param documentId Document ID
     * @param shareId Sharing ID
     * @return Response
     */
    @GET
    @Path("list")
    public Response list(
            @QueryParam("id") String documentId,
            @QueryParam("share") String shareId) {
        boolean authenticated = authenticate();
        
        // Check document visibility
        boolean delegatedAccessOnly = false;
        if (documentId != null) {
            if (!Strings.isNullOrEmpty(shareId)) {
                com.sismics.docs.core.model.jpa.Share activeShare =
                        com.sismics.docs.rest.util.ShareAccessUtil.resolveActiveShareForDocument(shareId, documentId);
                com.sismics.docs.rest.util.ShareAccessUtil.assertReadableContent(activeShare);
            }
            AclDao aclDao = new AclDao();
            if (!aclDao.checkPermission(documentId, PermType.READ, getTargetIdList(shareId))) {
                boolean delegatedAllowed = Strings.isNullOrEmpty(shareId)
                        && authenticated
                        && new com.sismics.docs.core.service.WorkflowDelegationService()
                                .hasActiveDelegatedStepForDocument(
                                        principal.getId(), getTargetIdList(null), isCurrentRequestDelegating(), documentId, new Date());
                if (!delegatedAllowed) {
                    throw new NotFoundException();
                }
                delegatedAccessOnly = true;
            }
        } else if (!authenticated) {
            throw new ForbiddenClientException();
        }

        FileDao fileDao = new FileDao();
        boolean includeCreator = authenticated
                && !delegatedAccessOnly
                && !principal.isGuest()
                && !"guest".equalsIgnoreCase(principal.getName())
                && Strings.isNullOrEmpty(shareId);
        UserDao userDao = includeCreator ? new UserDao() : null;
        java.util.Map<String, String> userNameCache = includeCreator ? new java.util.HashMap<>() : null;
        JsonArrayBuilder files = Json.createArrayBuilder();
        for (File fileDb : fileDao.getByDocumentId(principal.getId(), documentId)) {
            JsonObjectBuilder fb = RestUtil.fileToJsonObjectBuilder(fileDb);
            if (Strings.isNullOrEmpty(shareId)) {
                fb.add("editing_users_count",
                        com.sismics.docs.core.util.OnlyOfficeSessionTracker.getEditingUserCount(fileDb.getId()));
            }
            if (includeCreator && !Strings.isNullOrEmpty(fileDb.getUserId())) {
                String creatorUsername = userNameCache.computeIfAbsent(fileDb.getUserId(), uid -> {
                    User u = userDao.getById(uid);
                    return u != null ? u.getUsername() : "";
                });
                if (!creatorUsername.isEmpty()) {
                    fb.add("creator", creatorUsername);
                }
            }
            files.add(fb);
        }
        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("files", files);

        return Response.ok().entity(response.build()).build();
    }

    /**
     * List all versions of a file.
     *
     * @api {get} /file/:id/versions Get versions of a file
     * @apiName GetFileVersions
     * @apiGroup File
     * @apiParam {String} id File ID
     * @apiSuccess {Object[]} files List of files
     * @apiSuccess {String} files.id ID
     * @apiSuccess {String} files.name File name
     * @apiSuccess {String} files.version Zero-based version number
     * @apiSuccess {String} files.mimetype MIME type
     * @apiSuccess {String} files.create_date Create date (timestamp)
     * @apiError (client) ForbiddenError Access denied
     * @apiError (client) NotFound File not found
     * @apiPermission user
     * @apiVersion 1.5.0
     *
     * @param id File ID
     * @return Response
     */
    @GET
    @Path("{id: [a-z0-9\\-]+}/versions")
    public Response versions(@PathParam("id") String id) {
        if (!authenticate() || principal.isGuest() || "guest".equalsIgnoreCase(principal.getName())) {
            throw new ForbiddenClientException();
        }

        // Get file and require WRITE permission on its document (or ownership if orphan)
        File file = findFile(id, null);
        if (file.getDocumentId() != null) {
            if (!new AclDao().checkPermission(file.getDocumentId(), PermType.WRITE, getTargetIdList(null))) {
                throw new ForbiddenClientException();
            }
        } else if (principal.getId() == null || !principal.getId().equals(file.getUserId())) {
            throw new ForbiddenClientException();
        }

        FileDao fileDao = new FileDao();
        List<File> fileList = Lists.newArrayList(file);
        if (file.getVersionId() != null) {
            fileList = fileDao.getByVersionId(file.getVersionId());
        }

        boolean privileged = isPrivilegedUser();
        java.nio.file.Path baseDataDir = DirectoryUtil.getBaseDataDirectory();

        JsonArrayBuilder files = Json.createArrayBuilder();
        for (File fileDb : fileList) {
            long fileSize = fileDb.getSize() != null ? fileDb.getSize() : File.UNKNOWN_SIZE;
            if (fileSize == File.UNKNOWN_SIZE && fileDb.getName() != null) {
                try {
                    java.nio.file.Path p = DirectoryUtil.getStorageDirectory(fileDb).resolve(fileDb.getName());
                    if (Files.exists(p)) {
                        fileSize = Files.size(p);
                    }
                } catch (IOException ignored) {
                }
            }
            JsonObjectBuilder fb = Json.createObjectBuilder()
                    .add("id", fileDb.getId())
                    .add("processing", FileUtil.isProcessingFile(fileDb.getId()))
                    .add("name", JsonUtil.nullable(fileDb.getName()))
                    .add("version", fileDb.getVersion())
                    .add("version_label", JsonUtil.nullable(fileDb.getVersionLabel()))
                    .add("latest_version", fileDb.isLatestVersion())
                    .add("mimetype", fileDb.getMimeType())
                    .add("size", fileSize)
                    .add("create_date", fileDb.getCreateDate().getTime());
            if (privileged) {
                java.nio.file.Path storedPath = DirectoryUtil.getStorageDirectory(fileDb)
                        .resolve(Strings.nullToEmpty(fileDb.getName()));
                String relativePath;
                try {
                    relativePath = baseDataDir.relativize(storedPath).toString().replace('\\', '/');
                } catch (Exception e) {
                    relativePath = storedPath.toString().replace('\\', '/');
                }
                fb.add("storage_path", relativePath);
            }
            files.add(fb);
        }

        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("privileged", privileged)
                .add("swap_enabled", isDirectAdminMaintenanceEnabled())
                .add("file_delete", ConfigUtil.isFileDelete())
                .add("files", files);
        return Response.ok().entity(response.build()).build();
    }

    private static final com.sismics.docs.core.service.FileDiffService FILE_DIFF_SERVICE =
            new com.sismics.docs.core.service.FileDiffService();

    /**
     * Compare two versions within the same file version chain (Word, Excel, Plain Text, PDF).
     * Authenticated non-guest users with WRITE permission only; never exposed on public shares;
     * does not create document audit logs.
     */
    @GET
    @Path("diff")
    public Response diffVersions(
            @QueryParam("base") String baseId,
            @QueryParam("target") String targetId,
            @QueryParam("sheet") String sheetName) {
        if (!authenticate() || principal.isGuest() || "guest".equalsIgnoreCase(principal.getName())) {
            throw new ForbiddenClientException();
        }

        ConfigUtil.FileDiffConfig cfg = ConfigUtil.getFileDiffConfig();
        if (!cfg.isEnabled()) {
            throw new ClientException("FileDiffDisabled", "File version diff is disabled");
        }

        ValidationUtil.validateRequired(baseId, "base");
        ValidationUtil.validateRequired(targetId, "target");
        if (baseId.trim().equals(targetId.trim())) {
            throw new ClientException("SameVersionSelected", "Base and target versions must be different");
        }

        File baseFile = findFile(baseId.trim(), null);
        File targetFile = findFile(targetId.trim(), null);

        if (baseFile.getVersionId() == null
                || !baseFile.getVersionId().equals(targetFile.getVersionId())
                || !java.util.Objects.equals(baseFile.getDocumentId(), targetFile.getDocumentId())) {
            throw new ClientException("DifferentVersionChain", "Both files must belong to the same file version chain");
        }

        if (baseFile.getDocumentId() != null) {
            boolean hasWritePerm = new AclDao().checkPermission(
                    baseFile.getDocumentId(), PermType.WRITE, getTargetIdList(null));
            if (!hasWritePerm) {
                throw new ForbiddenClientException();
            }
        } else if (principal.getId() == null || !principal.getId().equals(baseFile.getUserId())) {
            throw new ForbiddenClientException();
        }

        java.nio.file.Path basePath = DirectoryUtil.getStorageDirectory(baseFile).resolve(Strings.nullToEmpty(baseFile.getName()));
        java.nio.file.Path targetPath = DirectoryUtil.getStorageDirectory(targetFile).resolve(Strings.nullToEmpty(targetFile.getName()));
        if (!Files.exists(basePath) || !Files.exists(targetPath)) {
            throw new NotFoundException();
        }

        UserDao userDao = new UserDao();
        User baseOwner = userDao.getById(baseFile.getUserId());
        User targetOwner = userDao.getById(targetFile.getUserId());

        Document doc = baseFile.getDocumentId() != null ? new DocumentDao().getById(baseFile.getDocumentId()) : null;
        boolean canDownload = checkDownloadAllowed(baseFile, doc) && checkDownloadAllowed(targetFile, doc);

        com.sismics.docs.core.service.FileDiffService.FileVersionInput baseInput =
                new com.sismics.docs.core.service.FileDiffService.FileVersionInput(
                        baseFile.getId(),
                        Strings.nullToEmpty(baseFile.getName()),
                        Strings.nullToEmpty(baseFile.getMimeType()),
                        (baseFile.getVersion() != null ? baseFile.getVersion() : 0) + 1,
                        baseFile.getVersionLabel(),
                        baseFile.getSize() != null ? baseFile.getSize() : 0L,
                        baseFile.getCreateDate() != null ? baseFile.getCreateDate().getTime() : 0L,
                        basePath,
                        baseOwner != null ? baseOwner.getPrivateKey() : null);

        com.sismics.docs.core.service.FileDiffService.FileVersionInput targetInput =
                new com.sismics.docs.core.service.FileDiffService.FileVersionInput(
                        targetFile.getId(),
                        Strings.nullToEmpty(targetFile.getName()),
                        Strings.nullToEmpty(targetFile.getMimeType()),
                        (targetFile.getVersion() != null ? targetFile.getVersion() : 0) + 1,
                        targetFile.getVersionLabel(),
                        targetFile.getSize() != null ? targetFile.getSize() : 0L,
                        targetFile.getCreateDate() != null ? targetFile.getCreateDate().getTime() : 0L,
                        targetPath,
                        targetOwner != null ? targetOwner.getPrivateKey() : null);

        com.sismics.docs.core.service.FileDiffService.DiffResponse result;
        try {
            result = FILE_DIFF_SERVICE.diff(baseInput, targetInput, sheetName, cfg);
        } catch (com.sismics.docs.core.service.FileDiffService.DiffFormatDisabledException e) {
            throw new ClientException("FileDiffFormatDisabled", e.getMessage());
        } catch (com.sismics.docs.core.service.FileDiffService.FileTooLargeException e) {
            throw new ClientException("FileTooLargeForDiff", e.getMessage());
        } catch (com.sismics.docs.core.service.FileDiffService.DiffBusyException e) {
            return Response.status(Status.SERVICE_UNAVAILABLE)
                    .entity(Json.createObjectBuilder()
                            .add("type", "FileDiffBusy")
                            .add("message", e.getMessage())
                            .build())
                    .build();
        } catch (Exception e) {
            throw new ServerException("FileDiffError", "Failed to compute file version diff", e);
        }

        return Response.ok().entity(serializeDiffResponse(result, canDownload)).build();
    }

    private jakarta.json.JsonObject serializeDiffResponse(
            com.sismics.docs.core.service.FileDiffService.DiffResponse res, boolean canDownload) {
        JsonObjectBuilder root = Json.createObjectBuilder()
                .add("status", res.status.name())
                .add("category", JsonUtil.nullable(res.category))
                .add("message", JsonUtil.nullable(res.message))
                .add("can_download", canDownload)
                .add("base_ext", JsonUtil.nullable(res.baseExt))
                .add("target_ext", JsonUtil.nullable(res.targetExt))
                .add("base_category", JsonUtil.nullable(res.baseCategory))
                .add("target_category", JsonUtil.nullable(res.targetCategory))
                .add("detected_encoding", JsonUtil.nullable(res.detectedEncoding))
                .add("input_truncated", res.inputTruncated)
                .add("base_total_units", res.baseTotalUnits)
                .add("target_total_units", res.targetTotalUnits)
                .add("base", buildDiffVersionMetaJson(res.baseMeta))
                .add("target", buildDiffVersionMetaJson(res.targetMeta));

        if (res.textDiff != null) {
            JsonArrayBuilder linesArr = Json.createArrayBuilder();
            for (com.sismics.docs.core.util.diff.MyersDiffUtil.TextDiffLine line : res.textDiff.lines) {
                JsonObjectBuilder lb = Json.createObjectBuilder()
                        .add("op", line.op.name())
                        .add("base_line", JsonUtil.nullable(line.baseLine))
                        .add("target_line", JsonUtil.nullable(line.targetLine))
                        .add("base_text", JsonUtil.nullable(line.baseText))
                        .add("target_text", JsonUtil.nullable(line.targetText));
                if (line.op == com.sismics.docs.core.util.diff.MyersDiffUtil.OpType.COLLAPSED) {
                    lb.add("skipped_count", line.skippedCount);
                }
                if (line.baseSpans != null) {
                    lb.add("base_spans", buildInlineSpansJson(line.baseSpans));
                }
                if (line.targetSpans != null) {
                    lb.add("target_spans", buildInlineSpansJson(line.targetSpans));
                }
                linesArr.add(lb);
            }
            root.add("text_diff", Json.createObjectBuilder()
                    .add("base_count", res.textDiff.baseCount)
                    .add("target_count", res.textDiff.targetCount)
                    .add("added_count", res.textDiff.addedCount)
                    .add("removed_count", res.textDiff.removedCount)
                    .add("modified_count", res.textDiff.modifiedCount)
                    .add("unchanged_count", res.textDiff.unchangedCount)
                    .add("change_ratio", Math.round(res.textDiff.changeRatio * 10000.0) / 10000.0)
                    .add("high_churn", res.textDiff.highChurn)
                    .add("diff_truncated", res.textDiff.diffTruncated)
                    .add("total_diff_items", res.textDiff.totalDiffItems)
                    .add("full_text_included", res.textDiff.fullTextIncluded)
                    .add("fallback_algorithm_used", res.textDiff.fallbackAlgorithmUsed)
                    .add("lines", linesArr));
        }

        if (res.excelSheets != null && !res.excelSheets.isEmpty()) {
            JsonArrayBuilder sheetsArr = Json.createArrayBuilder();
            for (com.sismics.docs.core.util.diff.XlsxStreamingDiffExtractor.SheetSummaryItem s : res.excelSheets) {
                sheetsArr.add(Json.createObjectBuilder()
                        .add("name", s.name)
                        .add("status", s.status.name())
                        .add("base_rows", s.baseRows)
                        .add("target_rows", s.targetRows)
                        .add("added_rows", s.addedRows)
                        .add("removed_rows", s.removedRows)
                        .add("modified_rows", s.modifiedRows)
                        .add("truncated_rows", s.truncatedRows)
                        .add("truncated_cols", s.truncatedCols));
            }
            root.add("excel_sheets", sheetsArr)
                    .add("excel_total_sheets", res.excelTotalSheets)
                    .add("excel_sheets_truncated", res.excelSheetsTruncated);
        }

        if (res.activeSheetDiff != null) {
            com.sismics.docs.core.util.diff.XlsxStreamingDiffExtractor.SheetDiffDetail d = res.activeSheetDiff;
            JsonArrayBuilder colHeaders = Json.createArrayBuilder();
            for (String h : d.columnHeaders) {
                colHeaders.add(h);
            }
            JsonArrayBuilder headerVals = Json.createArrayBuilder();
            for (String hv : d.headerRowValues) {
                headerVals.add(hv);
            }
            JsonArrayBuilder rowsArr = Json.createArrayBuilder();
            for (com.sismics.docs.core.util.diff.XlsxStreamingDiffExtractor.ExcelDiffRow r : d.rows) {
                JsonObjectBuilder rb = Json.createObjectBuilder()
                        .add("op", r.op.name())
                        .add("base_row", JsonUtil.nullable(r.baseRowNum))
                        .add("target_row", JsonUtil.nullable(r.targetRowNum));
                if (r.op == com.sismics.docs.core.util.diff.MyersDiffUtil.OpType.COLLAPSED) {
                    rb.add("skipped_count", r.skippedCount);
                } else {
                    JsonArrayBuilder cellsArr = Json.createArrayBuilder();
                    for (com.sismics.docs.core.util.diff.XlsxStreamingDiffExtractor.CellDiff c : r.cells) {
                        cellsArr.add(Json.createObjectBuilder()
                                .add("col", c.colIndex)
                                .add("op", c.op.name())
                                .add("base", JsonUtil.nullable(c.baseValue))
                                .add("target", JsonUtil.nullable(c.targetValue)));
                    }
                    rb.add("cells", cellsArr);
                }
                rowsArr.add(rb);
            }
            root.add("active_sheet_diff", Json.createObjectBuilder()
                    .add("sheet_name", d.sheetName)
                    .add("status", d.status.name())
                    .add("column_headers", colHeaders)
                    .add("header_row_values", headerVals)
                    .add("base_row_count", d.baseRowCount)
                    .add("target_row_count", d.targetRowCount)
                    .add("added_rows", d.addedRows)
                    .add("removed_rows", d.removedRows)
                    .add("modified_rows", d.modifiedRows)
                    .add("unchanged_rows", d.unchangedRows)
                    .add("change_ratio", Math.round(d.changeRatio * 10000.0) / 10000.0)
                    .add("high_churn", d.highChurn)
                    .add("truncated_rows", d.truncatedRows)
                    .add("truncated_cols", d.truncatedCols)
                    .add("diff_truncated", d.diffTruncated)
                    .add("total_diff_rows", d.totalDiffRows)
                    .add("full_sheet_included", d.fullSheetIncluded)
                    .add("total_base_rows_raw", d.totalBaseRowsRaw)
                    .add("total_target_rows_raw", d.totalTargetRowsRaw)
                    .add("rows", rowsArr));
        }
        return root.build();
    }

    private jakarta.json.JsonObject buildDiffVersionMetaJson(com.sismics.docs.core.service.FileDiffService.FileVersionInput meta) {
        return Json.createObjectBuilder()
                .add("id", meta.id)
                .add("name", meta.name)
                .add("mimetype", meta.mimeType)
                .add("version", meta.versionNumber)
                .add("version_label", JsonUtil.nullable(meta.versionLabel))
                .add("size", meta.size)
                .add("create_date", meta.createTimestamp)
                .build();
    }

    private JsonArrayBuilder buildInlineSpansJson(
            List<com.sismics.docs.core.util.diff.MyersDiffUtil.InlineSpan> spans) {
        JsonArrayBuilder arr = Json.createArrayBuilder();
        for (com.sismics.docs.core.util.diff.MyersDiffUtil.InlineSpan s : spans) {
            arr.add(Json.createObjectBuilder()
                    .add("op", s.op.name())
                    .add("text", s.text));
        }
        return arr;
    }

    /**
     * Silently swap/replace an existing file version in-place without creating audit logs.
     * Restricted to administrators and tag_editor group members.
     *
     * @api {post} /file/:id/swap Silently replace an existing file version
     * @apiName PostFileSwap
     * @apiGroup File
     * @apiParam {String} id File ID of the version to replace
     * @apiParam {String} file Replacement file data (multipart/form-data)
     * @apiSuccess {String} status Status OK
     * @param id File ID
     * @param fileBodyPart New file data
     * @return Response
     */
    @POST
    @Path("{id: [a-z0-9\\-]+}/swap")
    @Consumes("multipart/form-data")
    public Response swap(
            @PathParam("id") String id,
            @FormDataParam("file") FormDataBodyPart fileBodyPart) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        if (!isDirectAdminMaintenanceEnabled()) {
            throw new ForbiddenClientException();
        }

        ValidationUtil.validateRequired(fileBodyPart, "file");

        File file = findFile(id, null);
        String language = null;
        if (file.getDocumentId() != null) {
            DocumentDao documentDao = new DocumentDao();
            Document document = documentDao.getById(file.getDocumentId());
            if (document != null) {
                language = document.getLanguage();
            }
        }

        String name = fileBodyPart.getContentDisposition() != null ?
                URLDecoder.decode(fileBodyPart.getContentDisposition().getFileName(), StandardCharsets.UTF_8) : file.getName();
        if (Strings.isNullOrEmpty(name)) {
            name = file.getName();
        }

        java.nio.file.Path unencryptedFile;
        long fileSize;
        try {
            unencryptedFile = AppContext.getInstance().getFileService().createTemporaryFile(name);
            Files.copy(fileBodyPart.getValueAs(InputStream.class), unencryptedFile, StandardCopyOption.REPLACE_EXISTING);
            fileSize = Files.size(unencryptedFile);
        } catch (IOException e) {
            throw new ServerException("StreamError", "Error reading the input file", e);
        }

        try {
            File updatedFile = FileUtil.swapFile(file, name, unencryptedFile, fileSize, language);

            JsonObjectBuilder response = Json.createObjectBuilder()
                    .add("status", "ok")
                    .add("id", updatedFile.getId())
                    .add("name", JsonUtil.nullable(updatedFile.getName()))
                    .add("mimetype", updatedFile.getMimeType())
                    .add("size", updatedFile.getSize());
            return Response.ok().entity(response.build()).build();
        } catch (IOException e) {
            JsonObjectBuilder response = Json.createObjectBuilder()
                    .add("status", "FileError")
                    .add("type", e.getMessage())
                    .add("message", e.getMessage());
            return Response.status(403).entity(response.build()).build();
        } catch (Exception e) {
            log.error("Error swapping file " + id, e);
            JsonObjectBuilder response = Json.createObjectBuilder()
                    .add("status", "FileError")
                    .add("type", "Exception")
                    .add("message", "Error swapping file");
            return Response.status(403).entity(response.build()).build();
        }
    }

    /**
     * Silently deletes a historical file version (non-latest) without creating audit logs.
     * Respects ConfigType.FILE_DELETE (permanent disk deletion vs. moving to delete/storage recycle directory).
     * Restricted to administrators and tag_editor group members when FILE_SWAP is enabled.
     *
     * @api {delete} /file/:id/version Delete a historical file version
     * @apiName DeleteFileVersion
     * @apiGroup File
     * @apiParam {String} id File ID of the historical version to delete
     * @apiSuccess {String} status Status OK
     * @param id File ID
     * @return Response
     */
    @DELETE
    @Path("{id: [a-z0-9\\-]+}/version")
    public Response deleteVersion(@PathParam("id") String id) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        if (!isDirectAdminMaintenanceEnabled()) {
            throw new ForbiddenClientException();
        }

        File file = findFile(id, null);
        if (file.isLatestVersion()) {
            throw new ClientException("CannotDeleteLatestVersion", "The current (latest) version of a file cannot be deleted.");
        }

        FileDao fileDao = new FileDao();
        fileDao.deleteSilently(file.getId());

        // Re-index remaining active versions so version numbers stay contiguous (0, 1, 2, ...)
        if (file.getVersionId() != null) {
            List<File> remainingVersions = fileDao.getByVersionId(file.getVersionId());
            for (int i = 0; i < remainingVersions.size(); i++) {
                File remFile = remainingVersions.get(i);
                if (remFile.getVersion() == null || remFile.getVersion() != i) {
                    remFile.setVersion(i);
                    fileDao.update(remFile);
                }
            }
        }

        // Update owner storage quota
        UserDao userDao = new UserDao();
        User owner = userDao.getById(file.getUserId());
        if (owner != null && file.getSize() != null && file.getSize() > 0) {
            owner.setStorageCurrent(Math.max(0L, owner.getStorageCurrent() - file.getSize()));
            userDao.updateQuota(owner);
        }

        // Delete or move physical file to recycle directory according to ConfigUtil.isFileDelete()
        try {
            FileUtil.delete(file);
        } catch (IOException e) {
            log.warn("Error removing physical file for deleted version " + file.getId(), e);
        }

        // Remove from search index
        try {
            AppContext.getInstance().getIndexingHandler().deleteDocument(file.getId());
        } catch (Exception e) {
            log.warn("Error removing deleted version from search index " + file.getId(), e);
        }

        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("status", "ok")
                .add("file_delete", ConfigUtil.isFileDelete());
        return Response.ok().entity(response.build()).build();
    }
    
    /**
     * Deletes a file.
     *
     * @api {delete} /file/:id Delete a file
     * @apiName DeleteFile
     * @apiGroup File
     * @apiParam {String} id File ID
     * @apiSuccess {String} status Status OK
     * @apiError (client) ForbiddenError Access denied
     * @apiError (client) NotFound File or document not found
     * @apiPermission user
     * @apiVersion 1.5.0
     *
     * @param id File ID
     * @return Response
     */
    @DELETE
    @Path("{id: [a-z0-9\\-]+}")
    public Response delete(
            @PathParam("id") String id,
            @QueryParam("silent") Boolean silent) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }

        // Get the file
        File file = findFile(id, null);
        if (file.getDocumentId() != null) {
            AclDao aclDao = new AclDao();
            if (!aclDao.checkPermission(file.getDocumentId(), PermType.WRITE, getTargetIdList(null))) {
                throw new ForbiddenClientException();
            }
        }

        // Delete the file
        FileDao fileDao = new FileDao();
        if (Boolean.TRUE.equals(silent) && isDirectAdminMaintenanceEnabled()) {
            fileDao.deleteSilently(file.getId());
        } else {
            fileDao.delete(file.getId(), principal.getId());
        }
        
        // Raise a new file deleted event
        FileDeletedAsyncEvent fileDeletedAsyncEvent = new FileDeletedAsyncEvent();
        fileDeletedAsyncEvent.setUserId(file.getUserId());
        fileDeletedAsyncEvent.setFileId(file.getId());
        fileDeletedAsyncEvent.setFileName(file.getName());
        fileDeletedAsyncEvent.setDucumentId(file.getDocumentId());
        fileDeletedAsyncEvent.setFileSize(file.getSize());
        ThreadLocalContext.get().addAsyncEvent(fileDeletedAsyncEvent);
        com.sismics.docs.core.util.OnlyOfficeSessionTracker.clearSession(file.getId());
        
        if (file.getDocumentId() != null) {
            // Raise a new document updated
            DocumentUpdatedAsyncEvent documentUpdatedAsyncEvent = new DocumentUpdatedAsyncEvent();
            documentUpdatedAsyncEvent.setUserId(principal.getId());
            documentUpdatedAsyncEvent.setDocumentId(file.getDocumentId());
            ThreadLocalContext.get().addAsyncEvent(documentUpdatedAsyncEvent);
        }
        
        // Always return OK
        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("status", "ok");
        return Response.ok().entity(response.build()).build();
    }
    
    /**
     * Returns a file.
     *
     * @api {get} /file/:id/data Get a file data
     * @apiName GetFile
     * @apiGroup File
     * @apiParam {String} id File ID
     * @apiParam {String} share Share ID
     * @apiParam {String="web","thumb","content"} [size] Size variation
     * @apiSuccess {Object} file The file data is the whole response
     * @apiError (client) SizeError Size must be web or thumb
     * @apiError (client) ForbiddenError Access denied or document not visible
     * @apiError (client) NotFound File not found
     * @apiError (server) ServiceUnavailable Error reading the file
     * @apiPermission none
     * @apiVersion 1.5.0
     *
     * @param fileId File ID
     * @return Response
     */
    @GET
    @Path("{id: [a-z0-9\\-]+}/data")
    @Produces(MediaType.WILDCARD)
    public Response data(
            @PathParam("id") final String fileId,
            @QueryParam("share") String shareId,
            @QueryParam("size") String size,
            @QueryParam("silent") Boolean silent) {
        authenticate();
        
        final String safeSize;
        if (size == null) {
            safeSize = null;
        } else if ("web".equals(size)) {
            safeSize = "web";
        } else if ("thumb".equals(size)) {
            safeSize = "thumb";
        } else if ("content".equals(size)) {
            safeSize = "content";
        } else {
            throw new ClientException("SizeError", "Size must be web, thumb or content");
        }

        // Get the file
        File file = findFile(fileId, shareId);

        // Check download permission when downloading raw data
        if (safeSize == null) {
            boolean isShareReq = !Strings.isNullOrEmpty(shareId);
            if (isShareReq) {
                com.sismics.docs.core.model.jpa.Share share =
                        com.sismics.docs.rest.util.ShareAccessUtil.resolveActiveShareForDocument(shareId, file.getDocumentId());
                if (share == null) {
                    throw new ForbiddenClientException();
                }
                com.sismics.docs.rest.util.ShareAccessUtil.assertExportAllowed(share);
            }
            if (!checkDownloadAllowed(file, null, isShareReq)) {
                throw new ForbiddenClientException();
            }
        }

        // Get the stored file
        UserDao userDao = new UserDao();
        java.nio.file.Path storedFile;
        String mimeType;
        boolean decrypt;
        if (safeSize != null) {
            if ("content".equals(safeSize)) {
                return Response.ok(Strings.nullToEmpty(file.getContent()))
                        .header(HttpHeaders.CONTENT_TYPE, "text/plain; charset=utf-8")
                        .build();
            }

            final String variantSuffix = "web".equals(safeSize) ? "_web" : "_thumb";
            final String fallbackResource = "web".equals(safeSize) ? "/image/file-web.png" : "/image/file-thumb.png";
            storedFile = DirectoryUtil.getStorageDirectory(file).resolve(file.getName() + variantSuffix);
            mimeType = MimeType.IMAGE_JPEG; // Thumbnails are JPEG
            decrypt = true; // Thumbnails are encrypted
            if (!Files.exists(storedFile)) {
                try {
                    storedFile = Paths.get(getClass().getResource(fallbackResource).toURI());
                } catch (URISyntaxException e) {
                    // Ignore
                }
                mimeType = MimeType.IMAGE_PNG;
                decrypt = false;
            }
        } else {
            storedFile = DirectoryUtil.getStorageDirectory(file).resolve(file.getName());
            mimeType = file.getMimeType();
            decrypt = true; // Original files are encrypted
        }
        
        // Stream the output and decrypt it if necessary
        StreamingOutput stream;
        
        // A file is always encrypted by the creator of it
        User user = userDao.getById(file.getUserId());
        
        // Write the decrypted file to the output
        InputStream fileInputStream = null;
        try {
            fileInputStream = Files.newInputStream(storedFile);
            final InputStream responseInputStream = decrypt ?
                    EncryptionUtil.decryptInputStream(fileInputStream, user.getPrivateKey()) : fileInputStream;
            fileInputStream = null; // Ownership transferred to responseInputStream / StreamingOutput
                    
            stream = outputStream -> {
                try {
                    ByteStreams.copy(responseInputStream, outputStream);
                } catch (IOException e) {
                    // Client abort or connection closed by client, ignore safely
                } finally {
                    try {
                        responseInputStream.close();
                    } catch (IOException e) {
                        // Ignore
                    }
                }
            };
        } catch (Exception e) {
            if (fileInputStream != null) {
                try {
                    fileInputStream.close();
                } catch (IOException ignored) {
                }
            }
            return Response.status(Status.SERVICE_UNAVAILABLE).build();
        }

        if (safeSize == null && !(Boolean.TRUE.equals(silent) && isPrivilegedUser())) {
            com.sismics.docs.core.util.AuditLogUtil.create(file, AuditLogType.DOWNLOAD, user.getId());
        }

        // Release pooled DB connection before streaming file bytes to the client
        com.sismics.docs.core.util.TransactionUtil.commitAndCloseEarly();

        // Remap active MIME types to prevent stored XSS via inline rendering (CWE-79).
        // Files detected as text/html, JS, SVG, or XHTML are served as opaque downloads
        // instead of being rendered in the application's origin.
        String servedMime = isActiveMime(mimeType) ? "application/octet-stream" : mimeType;
        String dispositionType = isActiveMime(mimeType) ? "attachment" : "inline";

        String filename = file.getFullName(safeSize != null ? "preview" : "data");
        String encodedFilename = filenameEncode(filename);
        String cleanAsciiFilename = filename.replaceAll("[^a-zA-Z0-9._-]", "_");
        String disposition = dispositionType + "; filename=\"" + cleanAsciiFilename + "\"; filename*=UTF-8''" + encodedFilename;

        Response.ResponseBuilder builder = Response.ok(stream)
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition)
                .header(HttpHeaders.CONTENT_TYPE, servedMime)
                .header("X-Content-Type-Options", "nosniff");
        if (decrypt) {
            builder.header(HttpHeaders.CACHE_CONTROL, "private, no-cache, must-revalidate")
                    .header(HttpHeaders.EXPIRES, "0");
        } else {
            // Do not cache the temporary thumbnail
            builder.header(HttpHeaders.CACHE_CONTROL, "no-store, must-revalidate")
                    .header(HttpHeaders.EXPIRES, "0");
        }
        return builder.build();
    }

    private String filenameEncode(String name) {
        try {
            return java.net.URLEncoder.encode(name, "UTF-8").replace("+", "%20");
        } catch (java.io.UnsupportedEncodingException e) {
            e.printStackTrace();
            return name;
        }
    }

    /**
     * Returns paginated UTF-8 text content of a file for in-modal preview (raw file content or OCR extracted content).
     * Uses bounded streaming chunks to prevent memory exhaustion on huge files while allowing all pages to be browsed.
     *
     * @param fileId File ID
     * @param shareId Share ID
     * @param pageParam 1-based page number
     * @param mode "raw" (default, reads physical file) or "ocr" (reads extracted text content)
     * @return Response with JSON { content, page, total_pages, total_size, mimetype }
     */
    @GET
    @Path("{id: [a-z0-9\\-]+}/text")
    public Response textPreview(
            @PathParam("id") final String fileId,
            @QueryParam("share") String shareId,
            @QueryParam("page") Integer pageParam,
            @QueryParam("mode") String mode) {
        authenticate();

        File file = findFile(fileId, shareId);
        int requestedPage = (pageParam != null && pageParam > 0) ? pageParam : 1;

        if ("ocr".equalsIgnoreCase(mode)) {
            String fullText = Strings.nullToEmpty(file.getContent());
            int pageChars = 50000;
            int totalPages = Math.max(1, (int) Math.ceil((double) fullText.length() / pageChars));
            int page = Math.min(requestedPage, totalPages);
            int start = (page - 1) * pageChars;
            int end = Math.min(fullText.length(), start + pageChars);
            String slice = start < fullText.length() ? fullText.substring(start, end) : "";

            JsonObjectBuilder response = Json.createObjectBuilder()
                    .add("content", slice)
                    .add("page", page)
                    .add("total_pages", totalPages)
                    .add("total_size", fullText.length())
                    .add("mimetype", JsonUtil.nullable(file.getMimeType()));
            return Response.ok().entity(response.build()).build();
        }

        java.nio.file.Path storedFile = DirectoryUtil.getStorageDirectory(file).resolve(file.getName());
        if (!Files.exists(storedFile)) {
            throw new NotFoundException();
        }

        UserDao userDao = new UserDao();
        User user = userDao.getById(file.getUserId());

        // Use 500 KB per page for HTML so normal HTML documents render in 1 page, and 100 KB per page for TXT/MD/CSV
        int chunkSizeBytes = MimeType.TEXT_HTML.equals(file.getMimeType()) ? (500 * 1024) : (100 * 1024);
        long totalBytes = (file.getSize() != null && file.getSize() > 0) ? file.getSize() : 0L;
        if (totalBytes <= 0) {
            try {
                totalBytes = Files.size(storedFile);
            } catch (IOException ignored) {
            }
        }
        int totalPages = Math.max(1, (int) Math.ceil((double) totalBytes / chunkSizeBytes));
        int page = Math.min(requestedPage, totalPages);
        long skipBytes = (long) (page - 1) * chunkSizeBytes;

        byte[] buf = new byte[chunkSizeBytes];
        int totalRead = 0;
        try (InputStream fileIn = Files.newInputStream(storedFile);
             InputStream in = EncryptionUtil.decryptInputStream(fileIn, user.getPrivateKey())) {
            long remainingSkip = skipBytes;
            while (remainingSkip > 0) {
                long skipped = in.skip(remainingSkip);
                if (skipped <= 0) {
                    if (in.read() < 0) {
                        break;
                    }
                    remainingSkip--;
                } else {
                    remainingSkip -= skipped;
                }
            }
            while (totalRead < chunkSizeBytes) {
                int r = in.read(buf, totalRead, chunkSizeBytes - totalRead);
                if (r < 0) {
                    break;
                }
                totalRead += r;
            }
        } catch (Exception e) {
            throw new ServerException("StreamError", "Error reading file text preview", e);
        }

        // Align start and end offsets to valid UTF-8 character boundaries so multibyte characters are never split
        int startOffset = 0;
        if (page > 1 && totalRead > 0) {
            while (startOffset < totalRead && startOffset < 4 && (buf[startOffset] & 0xC0) == 0x80) {
                startOffset++;
            }
        }
        int validEnd = totalRead;
        if (totalRead == chunkSizeBytes && page < totalPages) {
            while (validEnd > startOffset && (buf[validEnd - 1] & 0xC0) == 0x80) {
                validEnd--;
            }
            if (validEnd > startOffset && (buf[validEnd - 1] & 0x80) != 0) {
                validEnd--;
            }
        }

        String textChunk = validEnd > startOffset
                ? new String(buf, startOffset, validEnd - startOffset, StandardCharsets.UTF_8)
                : "";

        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("content", textChunk)
                .add("page", page)
                .add("total_pages", totalPages)
                .add("total_size", totalBytes)
                .add("mimetype", JsonUtil.nullable(file.getMimeType()));
        return Response.ok().entity(response.build()).build();
    }

    /**
     * Returns the file converted to a multi-page PDF (or the original if it is already a PDF).
     *
     * @param fileId File ID
     * @param shareId Share ID
     * @return Response with application/pdf stream
     */
    @GET
    @Path("{id: [a-z0-9\\-]+}/pdf")
    @Produces(MimeType.APPLICATION_PDF)
    public Response pdf(
            @PathParam("id") final String fileId,
            @QueryParam("share") String shareId) {
        authenticate();

        File file = findFile(fileId, shareId);
        UserDao userDao = new UserDao();
        User user = userDao.getById(file.getUserId());

        ConfigUtil.OnlyOfficeConfig ooCfg = ConfigUtil.getOnlyOfficeConfig();
        String ooCallbackBase = resolveOnlyOfficeCallbackBaseUrl(ooCfg);
        boolean fileEncrypt = ConfigUtil.isFileEncrypt();
        boolean allowOnlyOfficeConvert = principal != null
                && !principal.isAnonymous()
                && !principal.isGuest()
                && !"guest".equalsIgnoreCase(principal.getName())
                && Strings.isNullOrEmpty(shareId);

        // Release pooled DB connection before potentially slow OnlyOffice/local PDF conversion and streaming
        com.sismics.docs.core.util.TransactionUtil.commitAndCloseEarly();

        InputStream fileInputStream = null;
        try {
            java.nio.file.Path pdfFile = PdfUtil.getOrCreatePdfFile(file, user, ooCfg, ooCallbackBase, allowOnlyOfficeConvert);
            if (pdfFile == null || !Files.exists(pdfFile)) {
                throw new NotFoundException();
            }

            fileInputStream = Files.newInputStream(pdfFile);
            final InputStream responseInputStream = fileEncrypt ?
                    EncryptionUtil.decryptInputStream(fileInputStream, user.getPrivateKey()) : fileInputStream;
            fileInputStream = null; // Ownership transferred to responseInputStream / StreamingOutput

            StreamingOutput stream = outputStream -> {
                try {
                    ByteStreams.copy(responseInputStream, outputStream);
                } catch (IOException e) {
                    // Client abort or connection closed safely
                } finally {
                    try {
                        responseInputStream.close();
                    } catch (IOException ignored) {
                    }
                }
            };

            String filename = file.getName();
            int dotIdx = filename.lastIndexOf('.');
            String pdfName = (dotIdx > 0 ? filename.substring(0, dotIdx) : filename) + ".pdf";
            String encodedFilename = filenameEncode(pdfName);
            String cleanAsciiFilename = pdfName.replaceAll("[^a-zA-Z0-9._-]", "_");
            String disposition = "inline; filename=\"" + cleanAsciiFilename + "\"; filename*=UTF-8''" + encodedFilename;

            return Response.ok(stream, MimeType.APPLICATION_PDF)
                    .header(HttpHeaders.CACHE_CONTROL, "no-store, no-cache")
                    .header(HttpHeaders.CONTENT_DISPOSITION, disposition)
                    .header(HttpHeaders.EXPIRES, "0")
                    .build();
        } catch (WebApplicationException e) {
            if (fileInputStream != null) {
                try {
                    fileInputStream.close();
                } catch (IOException ignored) {
                }
            }
            throw e;
        } catch (Exception e) {
            if (fileInputStream != null) {
                try {
                    fileInputStream.close();
                } catch (IOException ignored) {
                }
            }
            log.error("Error generating PDF preview for file: " + fileId, e);
            return Response.status(Status.INTERNAL_SERVER_ERROR).build();
        }
    }

    /**
     * Returns all files from a document, zipped.
     *
     * @api {get} /file/zip Returns all files from a document, zipped.
     * @apiName GetFileZip
     * @apiGroup File
     * @apiParam {String} id Document ID
     * @apiParam {String} share Share ID
     * @apiSuccess {Object} file The ZIP file is the whole response
     * @apiError (client) NotFoundException Document not found
     * @apiError (server) InternalServerError Error creating the ZIP file
     * @apiPermission none
     * @apiVersion 1.5.0
     *
     * @param documentId Document ID
     * @param shareId Share ID
     * @return Response
     */
    @GET
    @Path("zip")
    @Produces({MediaType.APPLICATION_OCTET_STREAM, MediaType.TEXT_PLAIN})
    public Response zip(
            @QueryParam("id") String documentId,
            @QueryParam("share") String shareId) {
        authenticate();
        
        // Validate share expiration and export permission if accessed via share link
        com.sismics.docs.core.model.jpa.Share activeShare =
                com.sismics.docs.rest.util.ShareAccessUtil.resolveActiveShareForDocument(shareId, documentId);

        // Get the document
        DocumentDao documentDao = new DocumentDao();
        DocumentDto documentDto = documentDao.getDocument(documentId, PermType.READ, getTargetIdList(shareId));
        if (documentDto == null
                && Strings.isNullOrEmpty(shareId)
                && principal != null && !principal.isAnonymous() && !principal.isGuest()
                && new com.sismics.docs.core.service.WorkflowDelegationService()
                        .hasActiveDelegatedStepForDocument(
                                principal.getId(), getTargetIdList(null), isCurrentRequestDelegating(), documentId, new Date())) {
            documentDto = documentDao.getDocumentByIdWithoutAcl(documentId);
        }
        if (documentDto == null) {
            throw new NotFoundException();
        }

        // Check share export permission if accessed via share link
        if (!Strings.isNullOrEmpty(shareId)) {
            if (activeShare == null) {
                throw new ForbiddenClientException();
            }
            com.sismics.docs.rest.util.ShareAccessUtil.assertExportAllowed(activeShare);
        }

        // Check download permission via unified DownloadPolicyService
        boolean isShareZip = !Strings.isNullOrEmpty(shareId);
        com.sismics.docs.core.util.DownloadPolicyService.Decision zipDecision =
                com.sismics.docs.core.util.DownloadPolicyService.evaluate(
                        documentId,
                        documentDto.getUserId(),
                        documentDto.isAllowDownload(),
                        null,
                        principal != null ? principal.getId() : null,
                        !isShareZip && isPrivilegedUser(),
                        isShareZip,
                        true);
        if (!zipDecision.isAllowed()) {
            throw new ForbiddenClientException();
        }

        // Get files associated with this document
        FileDao fileDao = new FileDao();
        final List<File> fileList = fileDao.getByDocumentId(principal.getId(), documentId);
        String zipFileName = documentDto.getTitle().replaceAll("\\W+", "_");
        return sendZippedFiles(zipFileName, fileList);
    }

    /**
     * Returns a list of files, zipped
     *
     * @api {post} /file/zip Returns a list of files, zipped
     * @apiName GetFilesZip
     * @apiGroup File
     * @apiParam {String[]} files IDs
     * @apiSuccess {Object} file The ZIP file is the whole response
     * @apiError (client) NotFoundException Files not found
     * @apiError (server) InternalServerError Error creating the ZIP file
     * @apiPermission none
     * @apiVersion 1.11.0
     *
     * @param filesIdsList Files IDs
     * @return Response
     */
    @POST
    @Path("zip")
    @Produces({MediaType.APPLICATION_OCTET_STREAM, MediaType.TEXT_PLAIN})
    public Response zip(
            @FormParam("files") List<String> filesIdsList) {
        authenticate();
        List<File> fileList = findFiles(filesIdsList);
        if (!isPrivilegedUser()) {
            Map<String, Document> docCache = new HashMap<>();
            DocumentDao documentDao = new DocumentDao();
            for (File file : fileList) {
                Document doc = file.getDocumentId() != null ?
                        docCache.computeIfAbsent(file.getDocumentId(), documentDao::getById) : null;
                if (!checkDownloadAllowed(file, doc, false)) {
                    throw new ForbiddenClientException();
                }
            }
        }
        return sendZippedFiles("files", fileList);
    }

    /**
     * Sent the content of a list of files.
     */
    private Response sendZippedFiles(String zipFileName, List<File> fileList) {
        final UserDao userDao = new UserDao();

        // Create the ZIP stream
        StreamingOutput stream = outputStream -> {
            try (ZipOutputStream zipOutputStream = new ZipOutputStream(outputStream)) {
                // Add each file to the ZIP stream
                int index = 0;
                for (File file : fileList) {
                    java.nio.file.Path storedfile = DirectoryUtil.getStorageDirectory(file).resolve(file.getName());
                    InputStream fileInputStream = Files.newInputStream(storedfile);

                    // Add the decrypted file to the ZIP stream
                    // Files are encrypted by the creator of them
                    User user = userDao.getById(file.getUserId());
                    try (InputStream decryptedStream = EncryptionUtil.decryptInputStream(fileInputStream, user.getPrivateKey())) {
                        ZipEntry zipEntry = new ZipEntry(index + "-" + file.getFullName(Integer.toString(index)));
                        zipOutputStream.putNextEntry(zipEntry);
                        ByteStreams.copy(decryptedStream, zipOutputStream);
                        zipOutputStream.closeEntry();
                    } catch (Exception e) {
                        throw new WebApplicationException(e);
                    }
                    index++;
                    com.sismics.docs.core.util.AuditLogUtil.create(file, AuditLogType.DOWNLOAD, user.getId());
                }
            }
            outputStream.close();
        };


        // Write to the output
        return Response.ok(stream)                
                .header(HttpHeaders.CACHE_CONTROL, "no-store, no-cache")
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename*=utf-8''" + filenameEncode(  zipFileName + ".zip\"" ))
                .header(HttpHeaders.EXPIRES, "0")
                .header("Content-Type", "application/zip")
                .build();
    }

    /**
     * Find a file with access rights checking.
     *
     * @param fileId File ID
     * @param shareId Share ID
     * @return File
     */
    private File findFile(String fileId, String shareId) {
        FileDao fileDao = new FileDao();
        File file = fileDao.getFile(fileId);
        if (file == null) {
            throw new NotFoundException();
        }
        checkFileAccessible(shareId, file);
        return file;
    }


    /**
     * Find a list of files with access rights checking.
     *
     * @param filesIds Files IDs
     * @return List<File>
     */
    private List<File> findFiles(List<String> filesIds) {
        FileDao fileDao = new FileDao();
        List<File> files = fileDao.getFiles(filesIds);
        for (File file : files) {
            checkFileAccessible(null, file);
        }
        return files;
    }

    /**
     * Check if a file is accessible to the current user
     * @param shareId Share ID
     * @param file
     */
    private void checkFileAccessible(String shareId, File file) {
        if (file.getDocumentId() == null) {
            // It's an orphan file
            if (!file.getUserId().equals(principal.getId())) {
                // But not ours
                throw new ForbiddenClientException();
            }
        } else {
            if (!Strings.isNullOrEmpty(shareId)) {
                com.sismics.docs.core.model.jpa.Share activeShare =
                        com.sismics.docs.rest.util.ShareAccessUtil.resolveActiveShareForDocument(shareId, file.getDocumentId());
                com.sismics.docs.rest.util.ShareAccessUtil.assertReadableContent(activeShare);
            }
            // Check document accessibility
            AclDao aclDao = new AclDao();
            if (!aclDao.checkPermission(file.getDocumentId(), PermType.READ, getTargetIdList(shareId))) {
                boolean delegatedAllowed = Strings.isNullOrEmpty(shareId)
                        && file.isLatestVersion()
                        && principal != null
                        && !principal.isAnonymous()
                        && !principal.isGuest()
                        && !"guest".equalsIgnoreCase(principal.getName())
                        && new com.sismics.docs.core.service.WorkflowDelegationService()
                                .hasActiveDelegatedStepForDocument(
                                        principal.getId(), getTargetIdList(null), isCurrentRequestDelegating(), file.getDocumentId(), new Date());
                if (!delegatedAllowed) {
                    throw new ForbiddenClientException();
                }
            }
            // Historical (non-latest) versions require direct/inherited WRITE permission and are never exposed on shares
            if (!file.isLatestVersion()) {
                if (!Strings.isNullOrEmpty(shareId)
                        || principal == null
                        || principal.isAnonymous()
                        || principal.isGuest()
                        || "guest".equalsIgnoreCase(principal.getName())
                        || !aclDao.checkPermission(file.getDocumentId(), PermType.WRITE, getTargetIdList(null))) {
                    throw new ForbiddenClientException();
                }
            }
        }
    }

    /**
     * Checks if the current authenticated user is a privileged manager
     * (has ADMIN base function, or belongs to administrators / tag_editor group).
     *
     * @return true if privileged
     */
    private boolean isPrivilegedUser() {
        if (principal == null || principal.isAnonymous()) {
            return false;
        }
        if (hasBaseFunction(BaseFunction.ADMIN)) {
            return true;
        }
        GroupDao groupDao = new GroupDao();
        List<GroupDto> groupDtoList = groupDao.findByCriteria(
                new GroupCriteria().setUserId(principal.getId()).setRecursive(true), null);
        for (GroupDto groupDto : groupDtoList) {
            if ("administrators".equalsIgnoreCase(groupDto.getName())
                    || "tag_editor".equalsIgnoreCase(groupDto.getName())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Checks if downloading the given file is allowed under the download authorization matrix.
     *
     * @param file File to check
     * @param document Optional document instance, if already fetched
     * @return true if allowed, false otherwise
     */
    private boolean checkDownloadAllowed(File file, Document document) {
        return checkDownloadAllowed(file, document, false);
    }

    private boolean checkDownloadAllowed(File file, Document document, boolean isShareRequest) {
        if (document == null && file.getDocumentId() != null) {
            document = new DocumentDao().getById(file.getDocumentId());
        }
        return com.sismics.docs.core.util.DownloadPolicyService.evaluate(
                file.getDocumentId(),
                document != null ? document.getUserId() : null,
                document != null && document.isAllowDownload(),
                file.getUserId(),
                principal != null ? principal.getId() : null,
                !isShareRequest && isPrivilegedUser(),
                isShareRequest,
                true
        ).isAllowed();
    }

    /**
     * MIME types that must never be served inline, as they execute scripts
     * in the browser's rendering engine (CWE-79 / stored XSS via MIME confusion).
     */
    private static final List<String> ACTIVE_MIME_PREFIXES = List.of(
            "text/html",
            "text/javascript",
            "application/javascript",
            "application/xhtml+xml",
            "image/svg+xml"
    );

    /**
     * Returns true if the given MIME type can execute scripts when rendered
     * inline by a browser. Such files must be forced to download as
     * application/octet-stream with Content-Disposition: attachment.
     */
    private static boolean isActiveMime(String mimeType) {
        if (mimeType == null) return false;
        return ACTIVE_MIME_PREFIXES.stream().anyMatch(mimeType::startsWith);
    }

    private JsonArrayBuilder buildDuplicateFilesArray(String userId, String fileName) {
        JsonArrayBuilder arr = Json.createArrayBuilder();
        if (StringUtils.isEmpty(userId) || StringUtils.isEmpty(fileName)) {
            return arr;
        }
        FileDao fileDao = new FileDao();
        List<File> existing = fileDao.getByUserIdFileName(userId, StringUtils.abbreviate(fileName, 200));
        if (existing == null || existing.isEmpty()) {
            return arr;
        }
        DocumentDao documentDao = new DocumentDao();
        com.sismics.docs.core.dao.TagDao tagDao = new com.sismics.docs.core.dao.TagDao();
        List<String> targetIdList = getTargetIdList(null);
        for (File dup : existing) {
            JsonObjectBuilder obj = Json.createObjectBuilder()
                    .add("file_id", dup.getId())
                    .add("file_name", JsonUtil.nullable(dup.getName()))
                    .add("create_date", dup.getCreateDate() != null ? dup.getCreateDate().getTime() : 0L);
            if (!StringUtils.isEmpty(dup.getDocumentId())) {
                obj.add("document_id", dup.getDocumentId());
                Document doc = documentDao.getById(dup.getDocumentId());
                if (doc != null) {
                    obj.add("document_title", JsonUtil.nullable(doc.getTitle()));
                }
                List<com.sismics.docs.core.dao.dto.TagDto> docTags = tagDao.findByCriteria(
                        new com.sismics.docs.core.dao.criteria.TagCriteria()
                                .setTargetIdList(targetIdList)
                                .setDocumentId(dup.getDocumentId()),
                        null);
                JsonArrayBuilder tagsArr = Json.createArrayBuilder();
                for (com.sismics.docs.core.dao.dto.TagDto t : docTags) {
                    tagsArr.add(Json.createObjectBuilder()
                            .add("id", t.getId())
                            .add("name", t.getName())
                            .add("color", t.getColor()));
                }
                obj.add("tags", tagsArr);
            }
            arr.add(obj);
        }
        return arr;
    }
}
