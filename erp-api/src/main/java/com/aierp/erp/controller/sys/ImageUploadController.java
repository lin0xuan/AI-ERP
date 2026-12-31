package com.aierp.erp.controller.sys;

import com.aierp.common.AjaxResult;
import com.aierp.common.utils.FileUtils;
import com.aierp.security.annotation.AuthenticatedOnly;
import com.alibaba.fastjson2.JSONObject;
import com.qiniu.common.QiniuException;
import com.qiniu.common.Zone;
import com.qiniu.http.Response;
import com.qiniu.storage.Configuration;
import com.qiniu.storage.UploadManager;
import com.qiniu.util.Auth;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.support.PropertiesLoaderUtils;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;

@RestController
public class ImageUploadController {

    private static final Logger log = LoggerFactory.getLogger(ImageUploadController.class);
    private static final Set<String> ALLOWED_SUFFIXES = Set.of("gif", "jpg", "jpeg", "png");

    @AuthenticatedOnly(reason = "已登录用户上传业务图片，仅限 POST multipart 提交并校验图片扩展名，文件以内容哈希命名不可覆盖他人文件")
    @PostMapping("/api/sys-api/images/upload")
    public AjaxResult uploadImage(MultipartFile file) {
        if (file == null || file.isEmpty()) return AjaxResult.error(400, "请选择图片");
        String originalName = file.getOriginalFilename();
        if (StringUtils.isBlank(originalName) || !originalName.contains(".")) return AjaxResult.error(400, "文件名不合法");
        String fileSuffix = originalName.substring(originalName.lastIndexOf(".") + 1).toLowerCase(Locale.ROOT);
        if (!ALLOWED_SUFFIXES.contains(fileSuffix)) return AjaxResult.error(400, "不支持的格式");

        Properties properties;
        try {
            properties = PropertiesLoaderUtils.loadAllProperties("config.properties");
        } catch (IOException e) {
            log.error("加载对象存储配置文件失败", e);
            return AjaxResult.error("对象存储配置加载失败");
        }
        String qiniu_img_domain = properties.getProperty("qiniu_img_domain");
        String qiniu_access_key = properties.getProperty("qiniu_access_key");
        String qiniu_secret_key = properties.getProperty("qiniu_secret_key");
        String qiniu_bucket = properties.getProperty("qiniu_bucket");
        if (StringUtils.isBlank(qiniu_img_domain) || StringUtils.isBlank(qiniu_access_key)
                || StringUtils.isBlank(qiniu_secret_key) || StringUtils.isBlank(qiniu_bucket)) {
            return AjaxResult.error("请配置七牛云参数");
        }

        Auth auth = Auth.create(qiniu_access_key, qiniu_secret_key);
        String upToken = auth.uploadToken(qiniu_bucket);
        UploadManager uploadManager = new UploadManager(new Configuration(Zone.zone0()));
        try {
            Response response = uploadManager.put(file.getInputStream(), null, upToken, null, null);
            JSONObject res = JSONObject.parseObject(response.bodyString());
            String url = qiniu_img_domain + res.getString("key");
            AjaxResult ajax = AjaxResult.success();
            ajax.put("url", url);
            ajax.put("fileName", originalName);
            ajax.put("newFileName", FileUtils.getName(originalName));
            ajax.put("originalFilename", originalName);
            return ajax;
        } catch (QiniuException ex) {
            log.warn("七牛云图片上传失败: status={}", ex.response != null ? ex.response.statusCode : -1);
            return AjaxResult.error(500, "图片上传至对象存储失败，请稍后重试");
        } catch (IOException e) {
            log.warn("读取上传图片流失败: {}", e.toString());
            return AjaxResult.error(400, "图片读取失败，请重新上传");
        }
    }
}
