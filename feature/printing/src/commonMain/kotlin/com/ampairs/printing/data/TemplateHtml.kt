package com.ampairs.printing.data

import com.ampairs.file.api.FileEntityType
import com.ampairs.file.api.FileRepository
import com.ampairs.printing.core.model.Template
import com.ampairs.printing.core.model.TemplateKind

/** Uid of the stored HTML file this template is rendered from; null for templates built in the app. */
internal val Template.htmlFile: String?
    get() = htmlFileUid.takeIf { kind == TemplateKind.STATIC }

/** The HTML of [template], downloaded first when this device doesn't have it. Null when it has no file. */
internal suspend fun FileRepository.readHtml(template: Template): Result<String>? =
    template.htmlFile?.let { uid ->
        readFileBytes(FileEntityType.PRINT_TEMPLATE, template.id, uid).map { it.decodeToString() }
    }
