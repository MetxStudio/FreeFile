package com.freefile.tools.host

import com.freefile.tools.apps.appTools
import com.freefile.tools.binary.elfTools
import com.freefile.tools.compare.compareTools
import com.freefile.tools.device.deviceTools
import com.freefile.tools.docs.docTools
import com.freefile.tools.net.netTools
import com.freefile.tools.security.securityTools
import com.freefile.tools.storage.storageTools
import com.freefile.tools.viewer.viewerTools

/**
 * 全部非 APK 工具的注册目录。
 * 每个域文件导出 `xxxTools`，这里汇总；托盘与宿主页面都以此为准，避免两处维护。
 */
object ToolCatalog {

    val all: List<ToolDef> = buildList {
        addAll(storageTools)
        addAll(securityTools)
        addAll(compareTools)
        addAll(viewerTools)
        addAll(appTools)
        addAll(netTools)
        addAll(docTools)
        addAll(deviceTools)
        addAll(elfTools)
    }

    fun find(id: String): ToolDef? = all.firstOrNull { it.id == id }
}
