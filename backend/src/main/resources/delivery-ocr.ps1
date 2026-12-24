$ErrorActionPreference='Stop'
Add-Type -AssemblyName System.Runtime.WindowsRuntime
$null=[Windows.Storage.Streams.InMemoryRandomAccessStream,Windows.Storage.Streams,ContentType=WindowsRuntime]
$null=[Windows.Graphics.Imaging.BitmapDecoder,Windows.Graphics.Imaging,ContentType=WindowsRuntime]
$null=[Windows.Media.Ocr.OcrEngine,Windows.Foundation,ContentType=WindowsRuntime]
$null=[Windows.Data.Pdf.PdfDocument,Windows.Data.Pdf,ContentType=WindowsRuntime]
$tasks=[System.WindowsRuntimeSystemExtensions].GetMethods()|Where-Object {$_.Name -eq 'AsTask' -and $_.GetParameters().Count -eq 1}
$async=$tasks|Where-Object {$_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation' + [char]96 + '1'}|Select-Object -First 1
function Wait-SpdOperation($operation,[Type]$type){
 $task=$async.MakeGenericMethod($type).Invoke($null,@($operation))
 $task.GetAwaiter().GetResult()
}
function Read-SpdImage($source){
 $source.Seek(0)
 $decoder=Wait-SpdOperation ([Windows.Graphics.Imaging.BitmapDecoder]::CreateAsync($source)) ([Windows.Graphics.Imaging.BitmapDecoder])
 if([long]$decoder.PixelWidth*$decoder.PixelHeight -gt 19000000 -or [Math]::Max($decoder.PixelWidth,$decoder.PixelHeight) -gt [Windows.Media.Ocr.OcrEngine]::MaxImageDimension){throw 'Image dimensions'}
 $bitmap=Wait-SpdOperation ($decoder.GetSoftwareBitmapAsync()) ([Windows.Graphics.Imaging.SoftwareBitmap])
 try{
   $result=Wait-SpdOperation ($engine.RecognizeAsync($bitmap)) ([Windows.Media.Ocr.OcrResult])
   $text=($result.Lines|ForEach-Object {$_.Text}) -join [Environment]::NewLine
   if($latin){
     $other=Wait-SpdOperation ($latin.RecognizeAsync($bitmap)) ([Windows.Media.Ocr.OcrResult])
     $text=(($other.Lines|ForEach-Object {$_.Text}) -join [Environment]::NewLine)+[Environment]::NewLine+$text
   }
   [Console]::WriteLine([Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($text)))
 }finally{$bitmap.Dispose()}
}
$engine=[Windows.Media.Ocr.OcrEngine]::TryCreateFromUserProfileLanguages()
$english=[Windows.Media.Ocr.OcrEngine]::AvailableRecognizerLanguages|Where-Object {$_.LanguageTag -like 'en-*'}|Select-Object -First 1
if($english -and $engine.RecognizerLanguage.LanguageTag -ne $english.LanguageTag){$latin=[Windows.Media.Ocr.OcrEngine]::TryCreateFromLanguage($english)}
if(!$engine){throw 'Missing OCR language'}
$bytes=[Convert]::FromBase64String([Console]::ReadLine())
$inputStream=New-Object Windows.Storage.Streams.InMemoryRandomAccessStream
$writer=[System.IO.WindowsRuntimeStreamExtensions]::AsStreamForWrite($inputStream)
$writer.Write($bytes,0,$bytes.Length)
$writer.Flush()
$inputStream.Seek(0)
if([Text.Encoding]::ASCII.GetString($bytes,0,5) -eq '%PDF-'){
 $doc=Wait-SpdOperation ([Windows.Data.Pdf.PdfDocument]::LoadFromStreamAsync($inputStream)) ([Windows.Data.Pdf.PdfDocument])
 if($doc.PageCount -gt 20){throw 'PDF page limit'}
 $action=$tasks|Where-Object {$_.GetParameters()[0].ParameterType.Name -eq 'IAsyncAction'}|Select-Object -First 1
 for($i=0;$i -lt $doc.PageCount;$i++){
   $page=$doc.GetPage($i)
   $stream=New-Object Windows.Storage.Streams.InMemoryRandomAccessStream
   try{
     $options=New-Object Windows.Data.Pdf.PdfPageRenderOptions
     $scale=[Math]::Min(2.5,3000/[Math]::Max($page.Size.Width,$page.Size.Height))
     $options.DestinationWidth=[uint32]($page.Size.Width*$scale)
     $options.DestinationHeight=[uint32]($page.Size.Height*$scale)
     $null=$action.Invoke($null,@($page.RenderToStreamAsync($stream,$options))).GetAwaiter().GetResult()
     Read-SpdImage $stream
   }finally{$page.Dispose();$stream.Dispose()}
 }
}else{Read-SpdImage $inputStream}
