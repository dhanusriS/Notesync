package com.example.notessync

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.InputStream

object ImageUtils {
    /**
     * Processes an image for upload: resizes, corrects orientation, and applies advanced processing.
     * Balanced for high quality and memory efficiency (WhatsApp style).
     */
    fun processImageForUpload(context: Context, uri: Uri, maxDimension: Int = 2560, isSticker: Boolean = false): ByteArray? {
        var bitmap: Bitmap? = null
        try {
            // 1. Decode bounds to check dimensions
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { 
                BitmapFactory.decodeStream(it, null, options) 
            }

            // 2. Calculate safe inSampleSize to avoid OOM during initial decode
            // We want to decode to something slightly larger than target, then scale down precisely.
            var inSampleSize = 1
            if (options.outHeight > maxDimension || options.outWidth > maxDimension) {
                val halfHeight = options.outHeight / 2
                val halfWidth = options.outWidth / 2
                while (halfHeight / inSampleSize >= maxDimension || halfWidth / inSampleSize >= maxDimension) {
                    inSampleSize *= 2
                }
            }

            // 3. Decode with inSampleSize
            options.inJustDecodeBounds = false
            options.inSampleSize = inSampleSize
            bitmap = context.contentResolver.openInputStream(uri)?.use { 
                BitmapFactory.decodeStream(it, null, options) 
            } ?: return null

            // 4. Handle orientation (EXIF)
            val matrix = getOrientationMatrix(context, uri)
            if (!matrix.isIdentity) {
                val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
                if (rotated != bitmap) {
                    bitmap.recycle()
                    bitmap = rotated
                }
            }

            // 5. Final high-quality resize to target dimension
            // This removes the "graininess" from inSampleSize aliasing
            val currentWidth = bitmap.width
            val currentHeight = bitmap.height
            
            if (currentWidth > maxDimension || currentHeight > maxDimension) {
                val ratio = currentWidth.toFloat() / currentHeight.toFloat()
                val targetWidth: Int
                val targetHeight: Int
                
                if (ratio > 1) {
                    targetWidth = maxDimension
                    targetHeight = (maxDimension / ratio).toInt()
                } else {
                    targetHeight = maxDimension
                    targetWidth = (maxDimension * ratio).toInt()
                }
                
                val scaled = Bitmap.createScaledBitmap(bitmap, targetWidth, targetHeight, true)
                if (scaled != bitmap) {
                    bitmap.recycle()
                    bitmap = scaled
                }
            }

            // 6. Advanced Post-Processing (Tone & Visual Clarity)
            bitmap = applyAdvancedProcessing(bitmap)

            // 7. Compress
            val stream = ByteArrayOutputStream()
            if (isSticker) {
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
            } else {
                bitmap.compress(Bitmap.CompressFormat.JPEG, 90, stream)
            }
            val result = stream.toByteArray()
            
            return result
        } catch (e: Exception) {
            e.printStackTrace()
            return null
        } finally {
            bitmap?.recycle()
        }
    }

    /**
     * Decodes a bitmap for display, optimized for memory.
     */
    fun decodeSampledBitmap(context: Context, uriString: String, maxDimension: Int = 1024): Bitmap? {
        try {
            val uri = Uri.parse(uriString)
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            
            if (uriString.startsWith("content://")) {
                context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            } else {
                BitmapFactory.decodeFile(uriString, options)
            }

            var inSampleSize = 1
            if (options.outHeight > maxDimension || options.outWidth > maxDimension) {
                val halfHeight = options.outHeight / 2
                val halfWidth = options.outWidth / 2
                while (halfHeight / inSampleSize >= maxDimension || halfWidth / inSampleSize >= maxDimension) {
                    inSampleSize *= 2
                }
            }

            options.inJustDecodeBounds = false
            options.inSampleSize = inSampleSize
            
            var bmp = if (uriString.startsWith("content://")) {
                context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            } else {
                BitmapFactory.decodeFile(uriString, options)
            } ?: return null

            val matrix = getOrientationMatrix(context, uri)
            if (!matrix.isIdentity) {
                val rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, matrix, true)
                if (rotated != bmp) {
                    bmp.recycle()
                    bmp = rotated
                }
            }
            
            return bmp
        } catch (e: Exception) {
            e.printStackTrace()
            return null
        }
    }

    private fun applyAdvancedProcessing(bitmap: Bitmap): Bitmap {
        return try {
            // Tone Correction (Contrast, Brightness, Saturation)
            // This makes images look more vibrant and professional
            val contrast = 1.15f
            val brightness = 2f
            val saturation = 1.05f
            
            val cm = android.graphics.ColorMatrix().apply {
                // Combined matrix for Contrast and Saturation boost
                val t = (1.0f - contrast) / 2.0f * 255.0f
                set(floatArrayOf(
                    contrast * saturation, 0f, 0f, 0f, brightness + t,
                    0f, contrast * saturation, 0f, 0f, brightness + t,
                    0f, 0f, contrast * saturation, 0f, brightness + t,
                    0f, 0f, 0f, 1f, 0f
                ))
            }
            
            val processed = Bitmap.createBitmap(bitmap.width, bitmap.height, bitmap.config ?: Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(processed)
            val paint = android.graphics.Paint().apply {
                colorFilter = android.graphics.ColorMatrixColorFilter(cm)
                isAntiAlias = true
                isFilterBitmap = true
            }
            canvas.drawBitmap(bitmap, 0f, 0f, paint)
            
            if (processed != bitmap) {
                bitmap.recycle()
            }
            processed
        } catch (e: Exception) {
            bitmap
        }   
    }

    private fun getOrientationMatrix(context: Context, uri: Uri): Matrix {
        val matrix = Matrix()
        return try {
            val exif = if (uri.toString().startsWith("content://")) {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N) {
                        ExifInterface(input)
                    } else null
                }
            } else {
                ExifInterface(uri.path ?: return matrix)
            }
            
            val orientation = exif?.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) ?: ExifInterface.ORIENTATION_NORMAL
            
            when (orientation) {
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
                ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> {
                    matrix.setRotate(180f)
                    matrix.postScale(-1f, 1f)
                }
                ExifInterface.ORIENTATION_TRANSPOSE -> {
                    matrix.setRotate(90f)
                    matrix.postScale(-1f, 1f)
                }
                ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
                ExifInterface.ORIENTATION_TRANSVERSE -> {
                    matrix.setRotate(-90f)
                    matrix.postScale(-1f, 1f)
                }
                ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(-90f)
                else -> {}
            }
            matrix
        } catch (e: Exception) {
            matrix
        }
    }
}
