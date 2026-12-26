package app;

import java.util.UUID;

final class RunsOptions {
  private RunsOptions() {}

  record Options(int limit, UUID before) {}

  static Options parse(String[] args) {
    int limit = 20;
    UUID before = null;
    boolean limitSeen = false, beforeSeen = false;
    for (int index=1; index<args.length; index+=2) {
      if (index+1>=args.length) throw usage();
      String option=args[index], value=args[index+1];
      if ("--limit".equals(option)) {
        if (limitSeen) throw usage();
        limitSeen=true;
        try { limit=Integer.parseInt(value); }
        catch (NumberFormatException exception) { throw new IllegalArgumentException("limit deve ser um inteiro entre 1 e 100"); }
        if (limit<1 || limit>100) throw new IllegalArgumentException("limit deve ser um inteiro entre 1 e 100");
      } else if ("--before".equals(option)) {
        if (beforeSeen) throw usage();
        beforeSeen=true;
        if (!value.matches("(?i)[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))
          throw new IllegalArgumentException("before deve ser um UUID válido");
        try { before=UUID.fromString(value); }
        catch (IllegalArgumentException exception) { throw new IllegalArgumentException("before deve ser um UUID válido"); }
      } else throw usage();
    }
    return new Options(limit,before);
  }

  private static IllegalArgumentException usage() { return new IllegalArgumentException("Uso: runs [--limit N] [--before RUN_ID]"); }
}
