/** 只将更新缓存中的 APK 临时授权给系统安装器。 */
package com.mcarplay.app.update

import androidx.core.content.FileProvider

/** 由 Android 无参构造的只读更新文件提供者，作用范围由 update_file_paths 限定。 */
class UpdateFileProvider : FileProvider()
