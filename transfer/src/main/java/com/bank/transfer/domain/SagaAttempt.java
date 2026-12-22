package com.bank.transfer.domain;

import java.util.UUID;

/**
 * Kaydı commit edilmiş bir deneme.
 *
 * @param version saga'yı alan işçinin numarası; saga başka işçiye geçtiyse artık geçersizdir
 * @param interrupted önceki işçi sonucu yazamadan durdu; çağrının yapılıp yapılmadığı bilinmiyor
 */
public record SagaAttempt(
    UUID transferId, SagaStep step, int number, long version, boolean interrupted) {}
