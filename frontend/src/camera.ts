/** ブラウザがカメラを使えるか（HTTPS か localhost でないと使えない） */
export function cameraSupported(): boolean {
  return typeof navigator !== 'undefined' && !!navigator.mediaDevices?.getUserMedia && window.isSecureContext
}
