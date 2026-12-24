import { miniappApi as api } from '../api/uniClient'

export interface PickedImage {
  data: ArrayBuffer
  fileName: string
  contentType: string
}

function contentTypeOf(name: string): string {
  const lower = name.toLowerCase()
  if (lower.endsWith('.png')) return 'image/png'
  if (lower.endsWith('.gif')) return 'image/gif'
  if (lower.endsWith('.webp')) return 'image/webp'
  if (lower.endsWith('.pdf')) return 'application/pdf'
  return 'image/jpeg'
}

function readFileBytes(filePath: string): Promise<ArrayBuffer> {
  return new Promise((resolve, reject) => {
    const fs = (uni as unknown as { getFileSystemManager?: () => {
      readFile: (opts: { filePath: string; success: (res: { data: ArrayBuffer }) => void; fail: (err: { errMsg?: string }) => void }) => void
    } }).getFileSystemManager?.()
    if (!fs?.readFile) {
      reject(new Error('当前环境不支持读取图片'))
      return
    }
    fs.readFile({
      filePath,
      success: (res) => resolve(res.data),
      fail: (err) => reject(new Error(err.errMsg || '读取图片失败')),
    })
  })
}

export function chooseImageFile(): Promise<PickedImage> {
  return new Promise((resolve, reject) => {
    const onSuccess = (paths: string[], names?: string[], types?: string[]) => {
      const filePath = paths[0]
      if (!filePath) {
        reject(new Error('未选择图片'))
        return
      }
      const rawName = names?.[0] || filePath.split('/').pop() || 'evidence.jpg'
      const fileName = rawName.split('?')[0] || 'evidence.jpg'
      const contentType = types?.[0] || contentTypeOf(fileName)
      void readFileBytes(filePath)
        .then((data) => resolve({ data, fileName, contentType }))
        .catch(reject)
    }
    const u = uni as unknown as Record<string, (opts: Record<string, unknown>) => void>
    if (typeof u.chooseMedia === 'function') {
      u.chooseMedia({
        count: 1,
        mediaType: ['image'],
        success: (res: { tempFiles?: Array<{ tempFilePath?: string; fileType?: string }> }) => {
          const f = res.tempFiles?.[0]
          if (!f?.tempFilePath) {
            reject(new Error('未选择图片'))
            return
          }
          onSuccess([f.tempFilePath], undefined, undefined)
        },
        fail: (err: { errMsg?: string }) => reject(new Error(err.errMsg || '选择图片失败')),
      })
      return
    }
    if (typeof u.chooseImage === 'function') {
      u.chooseImage({
        count: 1,
        success: (res: { tempFilePaths?: string[]; tempFiles?: Array<{ path?: string; name?: string; size?: number }> }) => {
          const paths = res.tempFilePaths?.length
            ? res.tempFilePaths
            : (res.tempFiles ?? []).map((f) => f.path ?? '').filter(Boolean)
          const names = res.tempFiles?.map((f) => f.name ?? '')
          onSuccess(paths, names)
        },
        fail: (err: { errMsg?: string }) => reject(new Error(err.errMsg || '选择图片失败')),
      })
      return
    }
    reject(new Error('当前环境不支持选择图片'))
  })
}

export async function uploadPickedImage(file: PickedImage, bizFolder = 'after-sales') {
  return api.uploadMedia(file.data, file.fileName, file.contentType, bizFolder)
}
