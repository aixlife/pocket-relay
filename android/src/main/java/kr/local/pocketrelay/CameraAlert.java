package kr.local.pocketrelay;

final class CameraAlert {
    static boolean waiting(boolean automatic, boolean connected, Throwable failure) {
        if (!automatic || connected) return false;
        for (Throwable cause = failure; cause != null; cause = cause.getCause())
            if (cause instanceof SecurityException) return false;
        return failure instanceof java.io.IOException
            || failure instanceof java.util.concurrent.TimeoutException
            || failure instanceof java.util.concurrent.ExecutionException
            || "블루투스 전송 대기 초과".equals(failure.getMessage());
    }
}
