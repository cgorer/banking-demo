package com.bank.transfer.workflow;

/**
 * Katılımcının kesin cevabı. Geçici ve belirsiz hatalar burada değil, istisna olarak döner.
 *
 * @param rejectionCode ret kodu; adım başarılıysa {@code null}
 */
public record StepResult(String rejectionCode) {}
