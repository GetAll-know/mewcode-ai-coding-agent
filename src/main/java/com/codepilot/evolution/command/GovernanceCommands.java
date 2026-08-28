package com.codepilot.evolution.command;

import com.codepilot.command.*;
import com.codepilot.evolution.governance.SessionDataGovernance;
import com.codepilot.runtime.spi.CommandContribution;
import java.util.Arrays;
import java.util.List;

public final class GovernanceCommands {
    private GovernanceCommands(){}
    public static void register(CommandRegistry registry,SessionDataGovernance governance,int retentionDays){
        contributions(governance, retentionDays).forEach(value ->
                registry.register(value.command(), value.handler()));
    }
    public static List<CommandContribution> contributions(SessionDataGovernance governance,int retentionDays){
        CommandContribution delete = new CommandContribution(new Command("evolution-delete-session","Delete one Session and write a tombstone",new String[]{},Command.CommandType.LOCAL,false),ctx->{
            try{
                String[] p=words(ctx.args()); requireConfirm(p,"Usage: /evolution-delete-session <session-id> --confirm");
                boolean changed=governance.deleteSession(p[0],"tui-user","explicit deletion");
                return changed?"Deleted Session "+p[0]+" and wrote tombstone.":"Session already deleted: "+p[0];
            }catch(Exception e){return "Error [evolution-delete-session]: "+com.codepilot.security.SensitiveText.error(e);}
        });
        CommandContribution cleanup = new CommandContribution(new Command("evolution-cleanup","Preview or apply retention cleanup",new String[]{},Command.CommandType.LOCAL,false),ctx->{
            try{
                String[] p=words(ctx.args()); boolean apply=Arrays.asList(p).contains("--apply");
                if(apply&&!Arrays.asList(p).contains("--confirm"))throw new SecurityException("--apply requires --confirm");
                var ids=governance.cleanup(retentionDays,!apply,"tui-user");
                return (apply?"Deleted":"Dry-run")+" expired Sessions: "+ids;
            }catch(Exception e){return "Error [evolution-cleanup]: "+com.codepilot.security.SensitiveText.error(e);}
        });
        return List.of(delete, cleanup);
    }
    private static String[] words(String value){return value==null||value.isBlank()?new String[0]:value.strip().split("\\s+");}
    private static void requireConfirm(String[] values,String usage){if(values.length<2||!Arrays.asList(values).contains("--confirm"))throw new SecurityException(usage);}
}
