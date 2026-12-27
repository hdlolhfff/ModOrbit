import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import static java.nio.charset.StandardCharsets.UTF_8;

class Resolver {
    private static final Pattern IDENTIFIER=Pattern.compile("[a-zA-Z0-9_-]+");
    private static final Pattern DIGEST=Pattern.compile("[0-9a-f]{128}");
    private static final Pattern PUBLIC_DIGEST=Pattern.compile("[0-9a-fA-F]{128}");
    private static final Pattern ARTIFACT_PATH=Pattern.compile("/data/[^/]+/versions/[^/]+/[^/]+");
    static final String MR="https://api.modrinth.com/v2/";
    static final int LIMIT=128*1024*1024;
    static final Map<String,String> RELEASES=Map.of(
        "autotext","https://github.com/Polyfrost/AutoText/releases/download/0.1.3/autotext-0.1.3%2B",
        "bettercloaks","https://github.com/Deftu/BetterCloaks/releases/download/v1.0.1/bettercloaks-1.0.1%2B");
    static boolean releaseUrl(String url){
        return RELEASES.values().stream().anyMatch(prefix->url.startsWith(prefix)&&
            url.substring(prefix.length()).matches("[0-9.]+[.]jar"));
    }
    private static URI checkedUri(String url)throws IOException{
        URI uri=URI.create(url);
        if(!"https".equals(uri.getScheme())||uri.getHost()==null||!uri.getHost().equals(uri.getRawAuthority())||
           !releaseUrl(url)&&!Set.of("api.modrinth.com","cdn.modrinth.com","piston-meta.mojang.com").contains(uri.getHost()))
            throw new IOException("Untrusted URL "+url);
        if("cdn.modrinth.com".equals(uri.getHost())){
            String[] path=uri.getRawPath().split("/",-1);
            if(path.length!=6)throw skip("Unverified Modrinth artifact path");
            checkArtifact(path[2],path[4],url);
        }
        return uri;
    }
    private static HttpURLConnection open(URI uri)throws IOException{
        return (HttpURLConnection)uri.toURL().openConnection();
    }
    static URI releaseRedirect(String location)throws IOException{
        URI asset;
        try{asset=URI.create(location==null?"":location);}
        catch(IllegalArgumentException ex){throw skip("Invalid GitHub redirect");}
        if(!"https".equals(asset.getScheme())||asset.getHost()==null||
            !asset.getHost().equals(asset.getRawAuthority())||
            !Set.of("release-assets.githubusercontent.com","objects.githubusercontent.com").contains(asset.getHost()))
            throw skip("Untrusted GitHub redirect");
        return asset;
    }
    private static final String AGENT="ModOrbit/"+Diagnostics.VERSION+" (local desktop installer)";
    static byte[] fetch(String url,int limit)throws IOException{
        // Large TLS transfers can stall the entire Mac verifier. Use the
        // system HTTPS client only for validated, digest-pinned CDN archives.
        if(url.startsWith("https://cdn.modrinth.com/")&&System.getProperty("os.name").startsWith("Mac")&&
           java.nio.file.Files.isExecutable(java.nio.file.Path.of("/usr/bin/curl"))){
            return macArchive(checkedUri(url),limit);
        }
        return fetch(url,limit,Resolver::open);
    }
    private static byte[] macArchive(URI uri,int limit)throws IOException{
        PreviewWork.checkpoint();
        // No shell, curlrc, URL globbing or redirects. The body goes only
        // to the bounded reader. Keep status separate from binary content.
        var builder=new ProcessBuilder("/usr/bin/curl","--disable","--silent","--fail","--globoff",
            "--proto","=https","--connect-timeout","10","--max-time","60","--max-filesize",String.valueOf(limit),
            "--user-agent",AGENT,"--write-out","%{stderr}%{http_code}","--url",uri.toASCIIString());
        builder.environment().clear();
        var process=builder.start();
        try(var body=process.getInputStream();var status=process.getErrorStream()){
            process.getOutputStream().close();
            byte[] bytes=readLimited(body,limit,-1);
            String code=new String(readLimited(status,3,-1),UTF_8);
            int exit=process.waitFor();
            requireArchiveResponse(exit,code);
            return bytes;
        }catch(InterruptedException cancelled){
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Preview cancelled");
        }finally{if(process.isAlive())process.destroyForcibly();}
    }
    static void requireArchiveResponse(int exit,String code)throws IOException{
        if(code.startsWith("3"))throw skip("Unexpected redirect from cdn.modrinth.com");
        if(exit!=0||!"200".equals(code))throw skip("Modrinth archive download failed (HTTP "+code+", curl "+exit+")");
    }
    interface Transport { HttpURLConnection connect(URI uri)throws IOException; }
    private static HttpURLConnection configured(Transport transport,URI uri)throws IOException{
        HttpURLConnection c=transport.connect(uri);
        c.setInstanceFollowRedirects(false);
        c.setConnectTimeout(10000);c.setReadTimeout(30000);
        c.setRequestProperty("User-Agent",AGENT);
        return c;
    }
    static byte[] fetch(String url,int limit,Transport transport)throws IOException{
        var request=configured(transport,checkedUri(url));
        // Only the two pinned GitHub releases may make a single asset hop.
        if(releaseUrl(url)&&request.getResponseCode()/100==3){
            String location=request.getHeaderField("Location");
            request.disconnect();
            request=configured(transport,releaseRedirect(location));
        }
        return readResponse(request,limit);
    }
    static byte[] readResponse(URLConnection c,int limit)throws IOException{
        if(c instanceof HttpURLConnection http&&http.getResponseCode()/100==3){
            http.disconnect();
            throw skip("Unexpected redirect from "+c.getURL().getHost());
        }
        try(var in=c.getInputStream()){
            return readLimited(in,limit,c.getContentLengthLong());
        }
    }
    // Avoid a single large readNBytes loop on compressed archives. Check
    // cancellation between reads and require progress even for custom streams.
    static byte[] readLimited(InputStream in,int limit,long expected)throws IOException{
        if(limit<0||expected>limit)throw skip("Size limit exceeded");
        byte[] data=new byte[expected<0?Math.min(limit,16384):(int)expected];
        int used=0;
        while(true){
            PreviewWork.checkpoint();
            if(used==data.length){
                int next=in.read();
                if(next<0)break;
                if(used==limit||expected>=0)throw skip("Size limit exceeded");
                data=Arrays.copyOf(data,(int)Math.min(limit,Math.max(1,2L*used)));
                data[used++]=(byte)next;
                continue;
            }
            int count=in.read(data,used,Math.min(data.length-used,65536));
            if(count<0)break;
            if(count==0)throw skip("Archive read made no progress");
            used+=count;
        }
        if(expected>=0&&used!=expected)throw skip("Truncated response or archive");
        return used==data.length?data:Arrays.copyOf(data,used);
    }
    // The desktop opts into bounded parallel reads. Workers share only response
    // text and the rate-limit clock. No project selection runs on a worker.
    final PreviewWork workers=new PreviewWork();
    private Consumer<String> progress;
    final DownloadCache downloads=new DownloadCache();
    void parallelChecks(Consumer<String> progress){
        this.progress=Objects.requireNonNull(progress);
        downloads.shareSession();
    }
    void indexLocal(Target target)throws IOException{
        if(progress==null||target==null)return;
        progress.accept("Looking for local JARs in mod folders, launcher caches and Downloads…");
        var index=LocalMods.scan(target.mods(),target.oneClientData(),
            java.nio.file.Path.of(System.getProperty("user.home")),Target.prism().getParent(),game);
        downloads.useLocal(index);
        progress.accept("Indexed "+index.count()+" local JARs. Only exact SHA-512 matches can be reused.");
    }
    int archiveBatch(){return progress==null?1:PreviewWork.ARCHIVES;}
    Map<String,String> cache=new ConcurrentHashMap<>();
    private final AtomicLong nextRequest=new AtomicLong();
    private static class Busy extends IOException{
        Busy(String message){super(message);}
    }
    private void waitForService()throws IOException{
        for(;;){
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Preview interrupted");
            long delay=nextRequest.get()-System.currentTimeMillis();
            if(delay<=0)return;
            if(delay>65000)throw new Busy("Modrinth rate limit. Try Preview again later.");
            try{Thread.sleep(delay);}
            catch(InterruptedException cancelled){
                Thread.currentThread().interrupt();
                throw new InterruptedIOException("Preview interrupted");
            }
        }
    }
    private byte[] metadata(String url)throws IOException{
        if(!url.startsWith(MR))return fetch(url,24000000);
        for(int attempt=0;;attempt++){
            waitForService();
            var request=configured(Resolver::open,checkedUri(url));
            request.setRequestProperty("Accept-Encoding","gzip");
            var prior=downloads.prior(url);
            if(prior!=null)request.setRequestProperty("If-None-Match",prior.tag());
            boolean finished=false;
            try{
                int code=request.getResponseCode();
                if(code==304&&prior!=null)return downloads.confirmed(prior);
                if(code==429){
                    int seconds=request.getHeaderFieldInt("Retry-After",request.getHeaderFieldInt("X-Ratelimit-Reset",5));
                    long resume=System.currentTimeMillis()+1000L*Math.max(1,seconds)+250;
                    long previousDelay=nextRequest.getAndAccumulate(resume,Math::max);
                    if(attempt>=1)throw new Busy("Modrinth rate limit (HTTP 429). Try again later.");
                    if(previousDelay<=System.currentTimeMillis()&&progress!=null)progress.accept("Modrinth is busy. Waiting before retrying…");
                }else if(code==408||code>=500){
                    if(attempt>=1)throw new IOException("Modrinth returned HTTP "+code);
                    nextRequest.accumulateAndGet(System.currentTimeMillis()+750,Math::max);
                }else{
                    if(code!=200)throw new IOException("Modrinth returned HTTP "+code);
                    // Limit both wire and decoded sizes. Never transform a JAR.
                    String coding=request.getContentEncoding();
                    byte[] bytes=readResponse(request,24000000);
                    if("gzip".equalsIgnoreCase(coding)){
                        try(var in=new java.util.zip.GZIPInputStream(new ByteArrayInputStream(bytes))){
                            bytes=readLimited(in,24000000,-1);
                        }
                    }else if(coding!=null&&!"identity".equalsIgnoreCase(coding)){
                        throw skip("Unsupported metadata encoding");
                    }
                    String policy=Objects.toString(request.getHeaderField("Cache-Control"),"");
                    if(!policy.toLowerCase(Locale.ROOT).contains("no-store"))
                        downloads.remember(url,request.getHeaderField("ETag"),bytes);
                    finished=true;
                    return bytes;
                }
            }catch(SocketTimeoutException|SocketException transientError){
                if(attempt>=1)throw transientError;
                nextRequest.accumulateAndGet(System.currentTimeMillis()+750,Math::max);
            }finally{
                if(!finished)request.disconnect();
            }
        }
    }
    String read(String url)throws IOException{
        PreviewWork.checkpoint();
        String saved=cache.get(url);
        if(saved!=null)return saved;
        String body=new String(metadata(url),UTF_8);
        String prior=cache.putIfAbsent(url,body);
        return prior==null?body:prior;
    }
    // Use only public catalog IDs for discovery. Local names, ownership hints,
    // paths and digests are never request parameters.
    private final Map<String,Json> publicRecords=new HashMap<>();
    // Only public metadata can populate this index. A possible owner is
    // evidence against a change, never authority to supply a dependency.
    private final Map<String,Set<String>> owners=new HashMap<>();
    private long generation;
    private final Set<String> watched=new HashSet<>();
    private void changed(String hash){if(watched.contains(hash))generation++;}
    long evidenceGeneration(){return generation;}
    Set<String> possibleOwners(String hash){return Set.copyOf(owners.getOrDefault(hash,Set.of()));}
    private void owner(String hash,String project){
        if(IDENTIFIER.matcher(project).matches()&&owners.computeIfAbsent(hash,k->new TreeSet<>()).add(project))
            changed(hash);
    }
    private final Set<String> ambiguousHashes=new HashSet<>();
    private final Map<String,Set<Json>> alternatives=new HashMap<>();
    private final Map<String,Set<String>> unresolvedTargets=new HashMap<>();
    boolean unresolvedTarget(String hash,String project){
        return unresolvedTargets.getOrDefault(hash,Set.of()).contains(project);
    }
    // Evidence is weaker than admission. Never discard a matching declaration
    // just because its artifact, filename or release identity is unusable.
    private void remember(String project,Json release){
        for(Json file:release.get("files").list()){
            String raw=file.get("hashes").str("sha512");
            String hash=raw.strip().toLowerCase(Locale.ROOT);
            if(!DIGEST.matcher(hash).matches())continue;
            boolean admitted=releaseIdentity(release)&&project.equals(release.str("project_id"))&&raw.equals(hash)&&
                file.str("filename").endsWith(".jar")&&
                release.get("dependencies").value() instanceof List&&
                release.get("files").list().stream().filter(f->hash.equalsIgnoreCase(
                    f.get("hashes").str("sha512").strip())).count()==1;
            try{checkPublicPath(project,release.str("id"),file.str("url"));}
            catch(IOException bad){admitted=false;}
            var records=alternatives.computeIfAbsent(hash,k->new LinkedHashSet<>());
            owner(hash,project);
            owner(hash,release.str("project_id"));
            if(records.add(release))changed(hash);
            if(!admitted||records.size()!=1){
                if(ambiguousHashes.add(hash))changed(hash);
                publicRecords.remove(hash);
            }else if(!ambiguousHashes.contains(hash))publicRecords.put(hash,release);
        }
    }
    static final String FAVORITA="XLpX6IPW", HELD="CmX8dOTD";
    static final Map<String,String> GROUP=Map.of(FAVORITA,"favorita","MaDESStl","omnicore",
        "T0Zb6DLv","textile","UhitUcEo","textualizer");
    static final String HOLD="Fabric 1.20.1: automatic Favorita 0.5.1 selection held. The original crashed with Favorita/OmniCore. "+
        "A diagnostic copy reached the menu and toggled the overlay with Favorita 0.5.1, OmniCore 0.10.0, Textile 0.5.2 and Textualizer 0.1.1. "+
        "Cause and original instance compatibility remain unverified.";
    boolean favoritaTarget(){return "1.20.1".equals(game)&&"fabric".equals(loader);}
    // Diagnostic observations are never used to select or authorize a release.
    String favoritaReport(Collection<Installer.Mod> installed){
        var reference=Map.of("favorita","0.5.1","omnicore","0.10.0","textile","0.5.2","textualizer","0.1.1");
        var out=new StringBuilder(HOLD).append("\nInstalled Fabric declarations / diagnostic copy");
        for(String id:List.of("favorita","omnicore","textile","textualizer")){
            var found=new ArrayList<String>();
            boolean indirect=false;
            for(var mod:installed)for(Json meta:mod.closure()){
                if(!Installer.identities(meta).contains(id))continue;
                if(meta!=mod.meta()||!id.equals(meta.str("id"))){indirect=true;continue;}
                String raw=meta.str("version");
                found.add(raw.matches("[a-zA-Z0-9.+_-]{1,100}")?raw:"unrecognized version");
            }
            String observed=indirect||found.size()>1?"ambiguous or nested":
                found.isEmpty()?"no direct declaration":found.getFirst();
            out.append("\n  ").append(id).append("    ").append(observed).append(" / ").append(reference.get(id));
        }
        return out.append("\nMatching versions do not prove the original works. No automatic repair.").toString();
    }
    boolean groupRisk;
    static boolean typed(Json j,String key){return j.get(key).value() instanceof String;}
    static boolean releaseIdentity(Json j){
        return typed(j,"id")&&typed(j,"project_id")&&IDENTIFIER.matcher(j.str("id")).matches()&&
            IDENTIFIER.matcher(j.str("project_id")).matches();
    }
    static boolean suspect(String version){
        if(!version.matches("[0-9]+([.][0-9]+){2}([+-][a-zA-Z0-9.+-]+)?"))return true;
        // Preserve the hold across build metadata and prerelease suffixes.
        try{return Versions.parse(version.split("[-+]",2)[0]).compareTo(Versions.parse("0.5.1"))==0;}
        catch(RuntimeException invalid){return true;}
    }
    boolean held(Json release){
        return favoritaTarget()&&FAVORITA.equals(release.str("project_id"))&&
            (HELD.equals(release.str("id"))||!typed(release,"version_number")||suspect(release.str("version_number")));
    }
    boolean risk(Installer.Mod mod){
        if(!favoritaTarget())return false;
        for(Json meta:mod.closure()){
            if(Installer.identities(meta).contains("favorita")&&
                (!"favorita".equals(meta.str("id"))||suspect(meta.str("version"))))return true;
            if(meta.get("depends").keys().contains("favorita"))return true;
        }
        return false;
    }
    boolean needsFavorita(Dependencies deps){
        return favoritaTarget()&&java.util.stream.Stream.concat(deps.edges().stream(),deps.embedded().stream())
            .anyMatch(n->FAVORITA.equals(n.id())||HELD.equals(n.pin()));
    }
    void guardGroup(String project,List<Need> needs)throws PolicyBlocked{
        if(favoritaTarget()&&groupRisk&&(GROUP.containsKey(project)||needs.stream().anyMatch(n->GROUP.containsKey(n.id()))))
            throw new PolicyBlocked(HOLD);
    }
    void guardMod(Installer.Mod mod)throws PolicyBlocked{
        if(risk(mod)||groupRisk&&mod.closure().stream().anyMatch(m->
            !Collections.disjoint(GROUP.values(),Installer.identities(m))||
            !Collections.disjoint(GROUP.values(),m.get("depends").keys())))throw new PolicyBlocked(HOLD);
    }
    static final String LANGUAGE_RELOAD="uLbm7CG6";
    List<Json> discoveryCatalog()throws IOException{
        var rows=catalogEntries();
        var ids=rows.stream().map(Resolver::id).toList();
        // This source snapshot ships 166 public projects and two pinned assets.
        if(ids.size()!=168||!ids.containsAll(RELEASES.keySet())||
           !ids.containsAll(List.of(MOUSE,BLOCKS))||ids.size()!=new HashSet<>(ids).size())
            throw skip("Incomplete or duplicate bundled discovery catalog");
        var expanded=new ArrayList<>(rows);
        // Recognition only. Never derive the request from a local filename or hash.
        if(!ids.contains(LANGUAGE_RELOAD))expanded.add(new Json(Map.of(
            "url","https://modrinth.com/mod/"+LANGUAGE_RELOAD,"name","Language Reload")));
        if(favoritaTarget())for(String project:new TreeSet<>(GROUP.keySet()))
            if(!ids.contains(project))expanded.add(new Json(Map.of("url","https://modrinth.com/mod/"+project)));
        return List.copyOf(expanded);
    }
    private final Set<String> discoveryProblems=new TreeSet<>();
    private final Map<String,Exception> prefetchErrors=new HashMap<>();
    private final Map<String,List<Json>> recovered=new HashMap<>();
    private final Map<String,String> projectNames=new HashMap<>();
    private String label(String project){
        String name=projectNames.getOrDefault(project,"");
        return name.isBlank()?project:name+" ["+project+"]";
    }
    private static String details(Exception e){
        return Objects.requireNonNullElse(e.getMessage(),e.getClass().getSimpleName());
    }
    private static String versionsUrl(String id){return MR+"project/"+id+"/version";}

    // Only prefetch public IDs from the catalog. Keep payloads and any local
    // identifiers out of these requests. Join all jobs before using the cache.
    private void prefetch(List<String> ids)throws IOException{
        if(progress==null)return;
        var pending=ids.stream().distinct().filter(id->!cache.containsKey(versionsUrl(id))&&
            !prefetchErrors.containsKey(id)&&!recovered.containsKey(id)).toList();
        if(pending.isEmpty())return;
        progress.accept("Checking "+pending.size()+" projects • up to "+PreviewWork.PAGES+" at once");
        for(int i=0;i<pending.size();i+=PreviewWork.PAGE_WINDOW){
            var group=pending.subList(i,Math.min(i+PreviewWork.PAGE_WINDOW,pending.size()));
            var replies=workers.batch(group,id->read(versionsUrl(id)));
            for(int j=0;j<group.size();j++){
                Exception e=replies.get(j).failure();
                if(e!=null)prefetchErrors.put(group.get(j),e);
            }
            progress.accept("Checked release lists   "+(i+group.size())+" / "+pending.size());
        }
    }
    void prefetchSelections()throws IOException{
        if(progress==null||roots.isEmpty())return;
        var ids=new ArrayList<String>();
        for(Json row:catalogEntries()){
            String id=id(row);
            projectNames.put(id,row.str("name"));
            if(roots.containsKey(id)&&row.str("external").isEmpty()&&blockedName(id).isEmpty()&&
                id.matches("[a-zA-Z0-9]{8}"))ids.add(id);
        }
        prefetch(ids);
    }

    // Recover an unavailable list via Modrinth's project version index. Every
    // public version must be present exactly once and belong to this project.
    private List<Json> indexedReleases(String id)throws IOException{
        Json index=Json.parse(read(MR+"project/"+valid(id)),true);
        var versions=index.get("versions").list();
        if(!typed(index,"id")||!id.equals(index.str("id"))||versions.isEmpty()||versions.size()>1024)
            throw skip("Missing or invalid version index");
        var unique=new LinkedHashSet<String>();
        for(Json v:versions){
            if(!(v.value() instanceof String key)||!key.matches("[a-zA-Z0-9]{8}")||!unique.add(key))
                throw skip("Invalid or repeated version ID");
        }
        return versionsById(id,List.copyOf(unique));
    }
    private List<Json> versionsById(String id,List<String> keys)throws IOException{
        var rows=new ArrayList<Json>();
        for(int i=0;i<keys.size();i+=40){
            var part=keys.subList(i,Math.min(i+40,keys.size()));
            String url=MR+"versions?ids=%5B%22"+String.join("%22%2C%22",part)+"%22%5D";
            var missing=new HashSet<>(part);
            for(Json release:Json.parse(read(url),true).list()){
                if(!releaseIdentity(release)||!id.equals(release.str("project_id"))||!missing.remove(release.str("id")))
                    throw skip("Invalid or repeated indexed release for "+id);
                if(!emptyListing(release)&&!completeRow(id,release))
                    throw skip("Invalid indexed file or missing SHA-512 for "+id+" / "+release.str("id"));
                rows.add(release);
            }
            if(!missing.isEmpty())throw skip("Version index is missing "+missing.size()+" releases");
        }
        return List.copyOf(rows);
    }
    // Re-request only incomplete versions. Permit filling an absent SHA-512
    // when every other field, including each file in order, is identical.
    private static boolean fillsMissingDigests(Json old,Json fresh){
        if(!(old.value() instanceof Map<?,?> a)||!(fresh.value() instanceof Map<?,?> b))return false;
        var restored=new LinkedHashMap<Object,Object>(a);
        var files=new ArrayList<Object>();
        var before=old.get("files").list();
        var after=fresh.get("files").list();
        if(before.isEmpty()||before.size()!=after.size())return false;
        for(int i=0;i<before.size();i++){
            Json prior=before.get(i);
            if(!(prior.value() instanceof Map<?,?> row)||!(prior.get("hashes").value() instanceof Map<?,?> h))return false;
            var hashes=new LinkedHashMap<Object,Object>(h);
            if(!hashes.containsKey("sha512"))hashes.put("sha512",after.get(i).get("hashes").str("sha512"));
            var file=new LinkedHashMap<Object,Object>(row);
            file.put("hashes",hashes);
            files.add(file);
        }
        restored.put("files",files);
        return restored.equals(b);
    }
    private List<Json> completePage(String id,List<Json> page)throws IOException{
        var missing=new LinkedHashMap<String,Json>();
        var seen=new HashSet<String>();
        for(Json row:page){
            String version=row.str("id");
            if(!releaseIdentity(row)||!id.equals(row.str("project_id"))||!seen.add(version))
                throw skip("Invalid or repeated release identity");
            if(emptyListing(row)||completeRow(id,row))continue;
            if(!version.matches("[a-zA-Z0-9]{8}")||missing.size()>=1024)throw skip("Missing release identity or SHA-512");
            missing.put(version,row);
        }
        if(missing.isEmpty())return page;
        if(progress!=null)progress.accept("Checking missing file hashes for "+label(id));
        for(Json fresh:versionsById(id,List.copyOf(missing.keySet()))){
            String key=fresh.str("id");
            if(!fillsMissingDigests(missing.get(key),fresh))throw skip("Conflicting or incomplete file evidence for "+key);
            missing.put(key,fresh);
        }
        var result=page.stream().map(row->missing.getOrDefault(row.str("id"),row)).toList();
        return result;
    }
    // Some historical catalog entries (e.g. Silk 1.6.0) have no artifacts
    // and no targets. Missing, null or malformed arrays are not empty arrays.
    private static boolean emptyListing(Json row){
        for(String field:List.of("files","loaders","game_versions","dependencies"))
            if(!(row.get(field).value() instanceof List<?> items)||!items.isEmpty())return false;
        return true;
    }
    private List<Json> usableListings(String id,List<Json> rows)throws IOException{
        if(rows.stream().noneMatch(Resolver::emptyListing))return rows;
        var usable=rows.stream().filter(r->!emptyListing(r)).toList();
        if(usable.isEmpty())throw skip("No published files for "+label(id));
        if(progress!=null)progress.accept("Ignored "+(rows.size()-usable.size())+" empty release listing(s) for "+label(id));
        return usable;
    }
    List<Json> projectReleases(String id,boolean requireEvidence)throws IOException{
        if(recovered.containsKey(id))return recovered.get(id);
        String url=versionsUrl(valid(id));
        String failure;
        List<Json> page=null;
        try{
            var prior=prefetchErrors.get(id);
            if(prior instanceof IOException e)throw e;
            if(prior!=null)throw new IOException(details(prior),prior);
            Json data=Json.parse(read(url),true);
            if(!(data.value() instanceof List))throw skip("Invalid release list");
            page=data.list();
            if(!requireEvidence)return page;
            failure="Empty release list";
        }catch(Busy limited){throw limited;}
        catch(IOException unavailable){
            if(!requireEvidence||Thread.currentThread().isInterrupted())throw unavailable;
            failure=details(unavailable);
        }
        if(page!=null&&!page.isEmpty()){
            var rows=usableListings(id,completePage(id,page));
            recovered.put(id,rows);
            cache.remove(url);
            return rows;
        }
        if(progress!=null)progress.accept("Retrying "+label(id)+" via the version index — "+failure);
        try{
            var rows=usableListings(id,indexedReleases(id));
            recovered.put(id,rows);
            return rows;
        }catch(IOException|RuntimeException e){
            throw new IOException(failure+". Version index — "+details(e),e);
        }
    }
    private static boolean completeRow(String project,Json release){
        return releaseIdentity(release)&&project.equals(release.str("project_id"))&&!release.get("files").list().isEmpty()&&
            release.get("files").list().stream().allMatch(f->typed(f.get("hashes"),"sha512")&&
                PUBLIC_DIGEST.matcher(f.get("hashes").str("sha512").strip()).matches());
    }
    private boolean matchingInstalled;
    void beginMatching(Collection<String> hashes){
        watched.addAll(hashes);
        matchingInstalled=!hashes.isEmpty();
    }
    void requireCompleteDiscovery()throws IOException{
        if(!discoveryProblems.isEmpty())throw skip("Incomplete public discovery: "+discoveryProblems);
    }
    void checkInstalledEvidence(Json record){
        if(record.value()==null)return;
        if(favoritaTarget()&&(held(record)||record.get("dependencies").list().stream().anyMatch(d->
            !"optional".equals(d.str("dependency_type"))&&!"incompatible".equals(d.str("dependency_type"))&&
            (FAVORITA.equals(d.str("project_id"))||HELD.equals(d.str("version_id"))))))groupRisk=true;
        try{
            var deps=dependencies(record);
            if(needsFavorita(deps))groupRisk=true;
        }
        catch(IOException failure){/* scoped targets are retained below */}
        if(incompleteReverse.contains(record))discoveryProblems.add("unresolved installed dependencies");
    }
    Map<String,Json> lookup(List<String> hashes)throws IOException{
        var result=publicSources(hashes,discoveryCatalog());
        requireCompleteDiscovery();
        return result;
    }
    private final Set<String> matchedPages=new HashSet<>();
    final Map<String,Json> publicSources(List<String> hashes,List<Json> catalog)throws IOException{
        // Reuse pages for resolution and update checks within this scan only.
        // An explicit rescan must not reveal previous matches by omitting
        // their URLs from the public catalogue request sequence.
        for(String id:matchedPages){
            recovered.remove(id);
            indexes.remove(id);
        }
        matchedPages.clear();
        Set<String> wanted=new TreeSet<>(hashes);
        beginMatching(wanted);
        // Fresh installations still need both excluded projects' digest
        // lists. No local identifier is included in either public request.
        // Scan the same public pages in the same order for every nonempty scan.
        // Include excluded projects for reverse constraints and digest evidence only.
        var projects=new ArrayList<String>();
        for(Json row:catalog){
            if(!row.str("external").isEmpty())continue;
            if(wanted.isEmpty()&&blockedName(id(row)).isEmpty()&&!(favoritaTarget()&&FAVORITA.equals(id(row))))continue;
            if(!row.str("url").matches("https://modrinth[.]com/mod/[a-zA-Z0-9]{8}")){
                discoveryProblems.add("invalid catalog entry");
                continue;
            }
            projects.add(id(row));
            projectNames.put(id(row),row.str("name"));
        }
        var priorPages=Set.copyOf(cache.keySet());
        for(int i=0;i<projects.size();i++){
            PreviewWork.checkpoint();
            // Bound response memory for catalog entries unrelated to this preview.
            if(i%PreviewWork.PAGE_WINDOW==0)prefetch(projects.subList(i,Math.min(i+PreviewWork.PAGE_WINDOW,projects.size())));
            String project=projects.get(i),url=versionsUrl(project);
            boolean cached=priorPages.contains(url)||recovered.containsKey(project),matched=false;
            try{
                for(Json release:projectReleases(project,true)){
                    Set<String> hashesOnPage=digests(release);
                    String blocked=held(release)?HOLD:blockedName(project);
                    if(!blocked.isEmpty())for(String digest:hashesOnPage)prohibit(digest,blocked);
                    if(Collections.disjoint(wanted,hashesOnPage))continue;
                    matched=true;
                    remember(project,release);
                }
            }catch(IOException|RuntimeException ex){
                discoveryProblems.add(label(project)+" — "+details(ex));
            }finally{
                if(!cached&&matched)matchedPages.add(project);
                if(!cached&&!matched){
                    cache.remove(url);
                    recovered.remove(project);
                }
            }
        }
        if(projects.isEmpty()&&(!wanted.isEmpty()||catalog.isEmpty()))discoveryProblems.add("empty public catalog");
        return localSources(wanted);
    }
    // Walking a matched declaration may expose another public release.
    // Repeat locally until every newly visible match has been examined.
    final Map<String,Json> localSources(Set<String> wanted){
        for(int round=0;round<32;round++){
            long before=generation;
            var result=collectSources(wanted);
            if(before==generation)return result;
        }
        discoveryProblems.add("unstable installed evidence");
        return Map.of();
    }
    private Map<String,Json> collectSources(Set<String> wanted){
        Map<String,Json> result=new HashMap<>();
        for(String hash:wanted){
            if(!ambiguousHashes.contains(hash)){
                if(publicRecords.containsKey(hash)){
                    Json record=publicRecords.get(hash);
                    checkInstalledEvidence(record);
                    result.put(hash,record);
                }
                continue;
            }
            // Do not choose between competing owners. Preserve the union of
            // their possible reverse constraints for this installed file.
            var targets=unresolvedTargets.computeIfAbsent(hash,k->new HashSet<>());
            for(Json record:List.copyOf(alternatives.getOrDefault(hash,Set.of()))){
                checkInstalledEvidence(record);
                targets.addAll(reverseTargets.getOrDefault(record,Set.of()));
            }
        }
        return discoveryProblems.isEmpty()?result:Map.of();
    }

    static Json source(Map<String,Json> sources,String hash){
        Json result=sources.getOrDefault(hash,new Json(null));
        return releaseIdentity(result)&&result.get("files").list().stream().filter(f->hash.equals(f.get("hashes").str("sha512"))).count()==1
            &&IDENTIFIER.matcher(result.str("project_id")).matches()&&IDENTIFIER.matcher(result.str("id")).matches()
            ?result:new Json(null);
    }
    void verifyGame()throws IOException{
        Json manifest=Json.parse(read("https://piston-meta.mojang.com/mc/game/version_manifest_v2.json"));
        if(manifest.get("versions").list().stream().noneMatch(v->game.equals(v.str("id"))&&"release".equals(v.str("type"))))
            throw skip("Not a confirmed Minecraft release "+game);
    }
    record Need(String id,String pin){}
    // Per-preview facts. Never carry an exclusion into a later preview.
    final Map<String,String> blockedHashes=new HashMap<>();
    private final Map<String,Set<String>> containers=new HashMap<>();
    private final Map<Json,Dependencies> parsed=new IdentityHashMap<>();
    // Retain the targets of partially readable reverse declarations even if
    // another declaration invalidates the enclosing record.
    private final Map<Json,Set<String>> reverseTargets=new IdentityHashMap<>();
    boolean uncertainReverseRecord(Json version){return invalid.containsKey(version);}
    boolean uncertainReverse(Json version,String project){
        return invalid.containsKey(version)&&reverseTargets.getOrDefault(version,Set.of()).contains(project);
    }
    private final Set<Json> incompleteReverse=Collections.newSetFromMap(new IdentityHashMap<>());
    private final Map<Json,String> invalid=new IdentityHashMap<>();
    static Set<String> digests(Json release){
        Set<String> result=new HashSet<>();
        for(Json file:release.get("files").list()){
            String hash=file.get("hashes").str("sha512").strip().toLowerCase(Locale.ROOT);
            if(DIGEST.matcher(hash).matches())result.add(hash);
        }
        return result;
    }
    void prohibit(String hash,String reason){
        var pending=new ArrayDeque<String>();
        pending.add(hash);
        while(!pending.isEmpty()){
            String key=pending.remove();
            if(blockedHashes.putIfAbsent(key,reason)==null)
                pending.addAll(containers.getOrDefault(key,Set.of()));
        }
    }
    void checkDigest(String hash)throws PolicyBlocked{
        if(blockedHashes.containsKey(hash))
            throw new PolicyBlocked("Download blocked for "+blockedHashes.get(hash)+" (identical prohibited bytes)");
    }
    record Embedded(String hash,List<Embedded> children){}
    record Dependencies(List<Need> required,List<Need> incompatible,List<Need> embedded,
                        List<Need> nestedNeeds,List<Embedded> artifacts){
        List<Need> edges(){
            var all=new ArrayList<>(required);
            all.addAll(nestedNeeds);
            return all;
        }
    }
    // Inspect the whole response before choosing a release. A later row
    // can identify the bytes advertised by an earlier row.
    void indexContent(List<Json> releases){
        for(Json v:releases){
            String name=held(v)?HOLD:blockedName(v.str("project_id"));
            if(!name.isEmpty())for(String hash:digests(v))prohibit(hash,name);
            if(v.get("dependencies").list().stream().anyMatch(d->d.str("dependency_type").equals("embedded")||
                !d.str("version_id").isEmpty()&&!d.str("dependency_type").equals("optional")))
                try{dependencies(v);}catch(IOException ignored){/* retained per release below */}
        }
    }
    Dependencies dependencies(Json version)throws IOException{
        if(invalid.containsKey(version))throw new PolicyBlocked(invalid.get(version));
        if(parsed.containsKey(version))return parsed.get(version);
        try{
            var targets=new HashSet<String>();
            reverseTargets.put(version,targets);
            var deps=walk(version,version,new HashSet<>(),new int[]{128},0,Set.of(),targets);
            parsed.put(version,deps);
            return deps;
        }catch(IOException|RuntimeException ex){
            String reason="Unverified dependencies: "+ex.getMessage();
            invalid.put(version,reason);
            throw new PolicyBlocked(reason);
        }
    }
    private Dependencies walk(Json root,Json version,Set<String> active,int[] remaining,int depth,Set<String> ancestors,Set<String> targets)throws IOException{
        if(depth>8||--remaining[0]<0)throw skip("Embedded metadata limit exceeded");
        var enclosing=new HashSet<>(ancestors);
        enclosing.addAll(digests(version));
        var declarations=version.get("dependencies");
        if(!(declarations.value() instanceof List)){
            incompleteReverse.add(root);
            throw skip("Invalid dependency metadata");
        }
        List<Need> required=new ArrayList<>(), incompatible=new ArrayList<>(), embedded=new ArrayList<>();
        List<Need> nested=new ArrayList<>();
        List<Embedded> artifacts=new ArrayList<>();
        String error=null;
        for(Json entry:declarations.list())try{
            String type=entry.str("dependency_type");
            if(type.equals("optional"))continue;
            String project=entry.str("project_id"),pin=entry.str("version_id");
            if(!project.isBlank())targets.add(project);
            if(entry.get("project_id").value()!=null&&!typed(entry,"project_id")||
                entry.get("version_id").value()!=null&&!typed(entry,"version_id"))throw skip("Invalid dependency identity");
            if(!Set.of("required","incompatible","embedded").contains(type))throw skip("Unknown dependency type");
            boolean inside=type.equals("embedded");
            if(isSlug(project))project=lookupProject(project);
            if(!project.isBlank())targets.add(project);
            if(inside&&!blockedName(project).isEmpty())
                for(String hash:enclosing)prohibit(hash,blockedName(project));
            if(inside&&pin.isEmpty()){
                incompleteReverse.add(root);
                if(!blockedName(project).isEmpty()){embedded.add(new Need(project,pin));continue;}
                valid(project);
                throw skip("Unresolved embedded release");
            }
            if(!pin.isEmpty())valid(pin);
            if(!pin.isEmpty()&&(project.isEmpty()||inside||type.equals("required")&&!blockedName(project).isEmpty())){
                if(remaining[0]<=0)throw skip("Embedded metadata limit exceeded");
                if(!inside)remaining[0]--;
                Json pinned=Json.parse(read(MR+"version/"+pin),true);
                if(!releaseIdentity(pinned)||!pin.equals(pinned.str("id")))throw skip("Dependency version mismatch");
                String child=valid(pinned.str("project_id"));
                if(isSlug(child))child=lookupProject(child);
                targets.add(child);
                remember(child,pinned);
                // External requirements identify the child's bytes only.
                if(!blockedName(child).isEmpty())
                    for(String hash:digests(pinned))prohibit(hash,blockedName(child));
                if(inside){
                    for(String hash:digests(pinned)){
                        containers.computeIfAbsent(hash,k->new HashSet<>()).addAll(enclosing);
                        if(blockedHashes.containsKey(hash))for(String parent:enclosing)prohibit(parent,blockedHashes.get(hash));
                    }
                    if(!blockedName(child).isEmpty())for(String hash:enclosing)prohibit(hash,blockedName(child));
                }
                if(!project.isEmpty()&&!project.equals(child))throw skip(inside?"Embedded project mismatch":"Dependency project mismatch");
                project=child;
                if(inside&&!blockedName(child).isEmpty()&&!(pinned.get("dependencies").value() instanceof List)){
                    // The payload is already prohibited. A preserved copy also
                    // needs complete reverse evidence to permit other changes.
                    remaining[0]--;
                    incompleteReverse.add(root);
                }else if(inside){
                    if(!active.add(pin))throw skip("Embedded metadata cycle");
                    try{
                        Dependencies sub=walk(root,pinned,active,remaining,depth+1,enclosing,targets);
                        if(blockedName(child).isEmpty()){
                            Json artifact=primaryJar(pinned);
                            String hash=artifact.get("hashes").str("sha512");
                            if(!DIGEST.matcher(hash).matches()||ambiguousHashes.contains(hash))
                                throw skip("Unverified embedded artifact");
                            checkArtifact(child,pin,artifact.str("url"));
                            watched.add(hash);
                            artifacts.add(new Embedded(hash,sub.artifacts()));
                        }
                        embedded.addAll(sub.embedded());
                        nested.addAll(sub.edges());
                        incompatible.addAll(sub.incompatible());
                    }finally{active.remove(pin);}
                }
            }
            (type.equals("required")?required:type.equals("embedded")?embedded:incompatible).add(new Need(valid(project),pin));
        }catch(IOException|RuntimeException ex){
            if(entry.str("dependency_type").equals("embedded"))
                for(String hash:enclosing)prohibit(hash,"unresolved embedded declaration");
            if(entry.str("dependency_type").equals("embedded")||
                !IDENTIFIER.matcher(entry.str("project_id")).matches()||isSlug(entry.str("project_id")))
                incompleteReverse.add(root);
            error=ex.getMessage()==null?"Malformed dependency":ex.getMessage();
        }
        for(Need child:embedded)if(!blockedName(child.id()).isEmpty())
            for(String hash:enclosing)prohibit(hash,blockedName(child.id()));
        if(error!=null)throw skip(error);
        return new Dependencies(required,incompatible,embedded,nested,List.copyOf(artifacts));
    }
    void verifyEmbedded(List<Embedded> expected,List<Embedded> actual)throws IOException{
        Set<String> used=new HashSet<>();
        for(Embedded proof:expected){
            var matches=actual.stream().filter(e->proof.hash().equals(e.hash())).toList();
            if(!used.add(proof.hash())||matches.size()!=1||ambiguousHashes.contains(proof.hash()))
                throw new PolicyBlocked("Unverified embedded artifact binding");
            checkDigest(proof.hash());
            verifyEmbedded(proof.children(),matches.getFirst().children());
        }
        for(Embedded item:actual){
            checkDigest(item.hash());
            if(!used.contains(item.hash()))verifyEmbedded(List.of(),item.children());
        }
    }
    void bindPayload(String hash,List<Embedded> expected,List<Embedded> actual)throws IOException{
        try{verifyEmbedded(expected,actual);}
        catch(IOException invalid){
            prohibit(hash,"unverified embedded bytes");
            throw invalid;
        }
    }
    static Json primaryJar(Json release)throws IOException{
        var files=release.get("files").list();
        var primary=files.stream().filter(f->f.str("primary").equals("true")||files.size()==1).toList();
        if(primary.size()!=1||!primary.getFirst().str("filename").endsWith(".jar")||
                !primary.getFirst().str("file_type").isBlank())throw skip("Ambiguous or missing primary JAR");
        return primary.getFirst();
    }
    static long fileSize(Json file){
        try{
            long size=Long.parseLong(file.str("size"));
            return size>0&&size<=LIMIT?size:-1;
        }catch(NumberFormatException unknown){return -1;}
    }
    record FileSpec(String id,String version,String name,String url,String hash,
                    List<Need> needs,List<Need> conflicts,List<Embedded> artifacts,long size){
        FileSpec(String id,String version,String name,String url,String hash,List<Need> needs,List<Need> conflicts){
            this(id,version,name,url,hash,needs,conflicts,List.of(),-1);
        }
    }
    final String game,loader;
    Resolver(String game,String loader){this.game=game;this.loader=loader;}
    static String id(Json m){
        if(!m.str("external").isEmpty())return m.str("external");
        String u=m.str("url");
        return u.substring(u.lastIndexOf('/')+1);
    }
    static final List<String> CATEGORIES=List.of("FPS","PvP","QoL");
    // Catalog, API and ownership records carry case-sensitive project IDs.
    static final String MOUSE="aC3cM3Vq", BLOCKS="ONZm0H7Y", LOADING_SCREEN="xAGJ6rQS";
    static String blockedName(String id){
        return switch(id){
            case LOADING_SCREEN,"mod-loading-screen" -> "Mod Loading Screen";
            case MOUSE -> "Mouse Tweaks";
            case BLOCKS -> "Better Block Entities";
            default -> "";
        };
    }
    // A short slug such as bbe requires canonical metadata. A Fabric
    // compatibility claim ("provides") is never proof of project ownership.
    static boolean isSlug(String input){
        return Set.of("mouse-tweaks","mousetweaks","bbe","better-block-entities").contains(input.toLowerCase(Locale.ROOT));
    }
    static String fabricProject(String id){
        return switch(id){
            case "mousetweaks" -> MOUSE;
            case "bbe" -> BLOCKS;
            case "mod-loading-screen" -> LOADING_SCREEN;
            default -> "";
        };
    }
    static class PolicyBlocked extends IOException{
        PolicyBlocked(String reason){super(reason);}
    }
    void checkRequiredPin(Need need)throws IOException{}
    void skippedRelease(String project,String version,String reason){}
    static void requireAllowed(String id)throws IOException{
        String blocked=blockedName(id);
        if(!blocked.isEmpty())throw new PolicyBlocked("Download blocked for "+blocked+" ["+id+"]");
        if(EXCLUDED_PROJECTS.contains(id))throw skip("Excluded project "+id);
    }
    void checkProject(String id)throws IOException{
        if(id.equalsIgnoreCase("Mod Loading Screen"))requireAllowed(LOADING_SCREEN);
        if(id.equalsIgnoreCase("Mouse Tweaks"))requireAllowed(MOUSE);
        if(id.equalsIgnoreCase("Better Block Entities"))requireAllowed(BLOCKS);
        requireAllowed(id);
        if(isSlug(id)&&!aliases.containsKey(id)){
            String key=lookupProject(id);
            requireAllowed(key);
            aliases.put(id,key);
        }
        requireAllowed(aliases.getOrDefault(id,id));
    }
    void checkRequirements(List<Need> needs)throws IOException{
        for(Need need:needs){
            try{checkProject(need.id());}
            catch(IOException ex){throw new PolicyBlocked("Required dependency blocked: "+ex.getMessage());}
        }
    }
    void checkDependencies(Dependencies deps)throws IOException{
        checkRequirements(deps.edges());
        if(needsFavorita(deps))throw new PolicyBlocked(HOLD);
        for(Need need:deps.embedded()){
            try{checkProject(need.id());}
            catch(IOException ex){throw new PolicyBlocked("Embedded dependency blocked: "+ex.getMessage());}
        }
    }
    // Bind the payload URL to the release's verified project before opening it.
    // Reject ambiguous paths (including escaped separators and dot segments).
    static void checkArtifact(String project,String version,String url)throws IOException{
        requireAllowed(project);
        if(isSlug(project))throw skip("Expected canonical project ID in artifact path");
        if(RELEASES.containsKey(project)){
            if(releaseUrl(url)&&url.startsWith(RELEASES.get(project)))return;
            throw skip("Unverified GitHub asset for "+project);
        }
        checkPublicPath(project,version,url);
    }
    // Structural validation only. Payload entry points must use checkArtifact.
    private static void checkPublicPath(String project,String version,String url)throws IOException{
        URI uri;
        try{uri=URI.create(url);}catch(IllegalArgumentException ex){throw skip("Invalid mod URL");}
        if(!"https".equals(uri.getScheme())||!"cdn.modrinth.com".equals(uri.getRawAuthority())||
            uri.getRawQuery()!=null||uri.getRawFragment()!=null||!uri.normalize().equals(uri))
            throw skip("Unverified mod URL for "+project);
        String[] path=uri.getRawPath().split("/",-1);
        if(path.length!=6||!path[1].equals("data")||!path[3].equals("versions")||
            path[4].isEmpty()||path[5].isEmpty()||uri.getPath().contains("\\")||uri.getPath().contains("%")||
            Arrays.stream(uri.getPath().split("/")).anyMatch(s->s.equals(".")||s.equals(".."))||
            !ARTIFACT_PATH.matcher(uri.getPath()).matches())
            throw skip("Unverified Modrinth artifact path");
        if(!path[2].equals(project))requireAllowed(path[2]);
        if(!path[2].equals(valid(project)))throw skip("Artifact project mismatch for "+project);
        if(!path[4].equals(valid(version)))throw skip("Artifact version mismatch for "+project);
    }
    // These retired catalog projects must also stay out of transitive downloads.
    static final Set<String> EXCLUDED_PROJECTS=Set.of(
        LOADING_SCREEN,"q4fx1eTg","TQTTVgYE","L0bOPIqR","jE0SjGuf","BS28IdgO","CWqLEOPt",
        "aEK1KhsC","C5ECgibq","TsB0rgEK","rynRpwv0");
    static IOException skip(String reason){return new IOException(reason);}
    static String valid(String id)throws IOException{
        if(!IDENTIFIER.matcher(id).matches())throw skip("Missing or unsafe project ID");
        return id;
    }
    Map<String,String> aliases=new HashMap<>();
    String canonical(String input)throws IOException{
        checkProject(input);
        if(aliases.containsKey(input))return aliases.get(input);
        String key=lookupProject(input);
        requireAllowed(key);
        aliases.put(input,key);
        aliases.put(key,key);
        return key;
    }
    private String lookupProject(String input)throws IOException{
        Json project=Json.parse(read(MR+"project/"+valid(input)),true);
        if(!typed(project,"id"))throw skip("Invalid project identity");
        String key=valid(project.str("id"));
        if(!input.equals(key)&&!input.equalsIgnoreCase(project.str("slug")))throw skip("Project mismatch");
        String title=project.str("title");
        if(title.matches("[\\p{L}\\p{N} ._+()'&-]{1,90}"))projectNames.putIfAbsent(key,title);
        return key;
    }
    FileSpec resolve(String id,String pin)throws IOException{
        return candidate(id,pin,true);
    }
    Map<String,Set<String>> unsuitable=new HashMap<>();
    private Map<String,Json> catalog;
    private Json entry(String id)throws IOException{
        if(catalog==null){
            catalog=new HashMap<>();
            for(Json item:inventory())catalog.put(id(item),item);
        }
        return catalog.getOrDefault(id,new Json(null));
    }
    boolean bundled(Json item,String version,String hash){
        return game.equals("26.4.1")&&loader.equals("fabric")&&!version.isEmpty()&&
            version.equals(item.str("bundleVersion"))&&hash.equals(item.str("sha512"));
    }
    static java.time.Instant publication(Json row){
        try{return java.time.Instant.parse(row.str("date_published"));}
        catch(RuntimeException invalid){return java.time.Instant.MIN;}
    }
    // Keep release evidence and ordering for this resolver only. A page used
    // without installed matching cannot satisfy a later strict lookup.
    private record ReleaseIndex(boolean strict,String source,List<Json> rows){}
    private final Map<String,ReleaseIndex> indexes=new HashMap<>();
    private List<Json> choices(String id)throws IOException{
        ReleaseIndex prior=indexes.get(id);
        // A refreshed release list invalidates its sorted view. Fully verified
        // discovery pages are held separately in recovered.
        if(prior!=null&&(prior.strict||!matchingInstalled)&&
           Objects.equals(prior.source,cache.get(versionsUrl(id))))return prior.rows;
        List<Json> data;
        try{
            data=projectReleases(id,matchingInstalled);
        }catch(IOException|RuntimeException failure){
            if(matchingInstalled)discoveryProblems.add(label(id)+" — "+details(failure));
            throw failure;
        }
        // Parse each publication date once, even on projects with long histories.
        record Dated(Json row,java.time.Instant published){}
        var releases=data.stream().map(v->new Dated(v,publication(v)))
            .sorted(Comparator.comparing(Dated::published).reversed().thenComparing(d->d.row.str("id")))
            .map(Dated::row).toList();
        for(Json release:releases){
            PreviewWork.checkpoint();
            remember(id,release);
        }
        indexContent(releases);
        Set<String> versionsSeen=new HashSet<>();
        for(Json v:releases)if(id.equals(v.str("project_id"))&&!versionsSeen.add(v.str("id")))
            throw skip("Duplicate project release identity");
        indexes.put(id,new ReleaseIndex(matchingInstalled,cache.get(versionsUrl(id)),releases));
        return releases;
    }
    FileSpec candidate(String id,String pin,boolean checkPins)throws IOException{
        return candidate(id,pin,checkPins,Map.of());
    }
    FileSpec candidate(String id,String pin,boolean checkPins,Map<String,String> unavailableProviders)throws IOException{
        PreviewWork.checkpoint();
        checkProject(id);
        if(RELEASES.containsKey(id)){
            Json item=entry(id);
            Json asset=item.get("releases").get(game);
            if(!loader.equals("fabric")||(!pin.isEmpty()&&!pin.equals(item.str("version")))||
               !asset.str("url").startsWith(RELEASES.get(id))||!releaseUrl(asset.str("url"))||
               !DIGEST.matcher(asset.str("sha512")).matches())
                throw skip("No verified GitHub release for "+loader+" "+game);
            return new FileSpec(id,item.str("version"),asset.str("filename"),asset.str("url"),asset.str("sha512"),List.of(),List.of());
        }
        // Catalog URLs use project IDs. The release list below verifies project_id
        // directly, saving a redundant request per project during All previews.
        if(!isSlug(id)&&entry(id).value()!=null)aliases.put(id,id);
        id=canonical(id);
        Json item=entry(id);
        var releases=choices(id);
        String unavailable="";
        boolean policyFailure=false;
        versions: for(Json v:releases){
            PreviewWork.checkpoint();
            if(unsuitable.getOrDefault(id,Set.of()).contains(v.str("id")))continue;
            if(!releaseIdentity(v)||!id.equals(v.str("project_id"))||!v.get("loaders").has(loader)
                ||(!pin.isEmpty()&&!pin.equals(v.str("id"))))continue;
            {
                Json f;
                try{f=primaryJar(v);}
                catch(IOException ambiguous){unavailable=" "+ambiguous.getMessage();continue;}
                String hash=f.get("hashes").str("sha512");
                if(!typed(f.get("hashes"),"sha512")||!DIGEST.matcher(hash).matches())continue;
                if(!v.get("game_versions").has(game)&&!bundled(item,v.str("id"),hash))continue;
                checkArtifact(id,v.str("id"),f.str("url"));
                Dependencies deps;
                try{
                    if(held(v))throw new PolicyBlocked(HOLD);
                    deps=dependencies(v);
                    checkDependencies(deps);
                    checkDigest(hash);
                    for(Need need:deps.edges()){
                        // An older parent with the same unpinned requirement
                        // would repeat the very same failed resolution. Keep
                        // looking for a parent that drops it or pins a version.
                        String provider=unavailableProviders.get(need.id());
                        if("".equals(provider)){
                            if(!need.pin().isEmpty())continue;
                            policyFailure=true;
                            unavailable=" still requires unavailable "+need.id();
                            continue versions;
                        }
                        if(provider!=null)throw new PolicyBlocked("Still requires "+need.id()+" via "+provider);
                    }
                }
                catch(PolicyBlocked blocked){
                    if(!pin.isEmpty())throw blocked;
                    policyFailure=true;
                    unavailable=" "+blocked.getMessage();
                    skippedRelease(id,v.str("id"),blocked.getMessage());
                    continue versions;
                }
                List<Need> required=List.copyOf(new LinkedHashSet<>(deps.edges())), incompatible=deps.incompatible();
                // Only discard this candidate. Never mark a project globally
                // unsupported because another mod asks for an impossible pin.
                if(checkPins)for(Need dep:required)if(!dep.pin.isEmpty()){
                    var selected=files.get(dep.id);
                    if(selected!=null&&pinnedSelections.contains(dep.id)&&!dep.pin.equals(selected.version)){
                        deferred.computeIfAbsent(id,k->new HashSet<>()).add(dep.id);
                        unavailable=" conflicts with selected "+dep.id+" "+selected.version;
                        continue versions;
                    }
                    try{checkRequiredPin(dep);candidate(dep.id,dep.pin,false);}
                    catch(IOException e){
                        if(e instanceof PolicyBlocked)policyFailure=true;
                        unavailable=" missing exact requirement "+dep.id+" "+dep.pin+" ("+e.getMessage()+")";
                        continue versions;
                    }
                }
                FileSpec selected=new FileSpec(id,v.str("id"),f.str("filename"),f.str("url"),hash,required,incompatible,deps.artifacts(),fileSize(f));
                return selected;
            }
        }
        String problem="No verified unambiguous JAR for "+game+" / "+loader+(pin.isEmpty()?"":" pinned "+pin)+unavailable;
        if(policyFailure)throw new PolicyBlocked(problem);
        throw skip(problem);
    }
    static List<Json> inventory()throws IOException{
        return catalogEntries().stream().filter(m->blockedName(id(m)).isEmpty()).toList();
    }
    static List<Json> selection(List<String> categories)throws IOException{
        return catalogEntries().stream().filter(m->categories.contains("All")||categories.contains(m.str("category"))).toList();
    }
    // Keep excluded rows available for explicit SKIP messages in their categories.
    static List<Json> catalogEntries()throws IOException{
        try(var in=Resolver.class.getResourceAsStream("/inventory.json")){
            if(in==null)throw skip("Missing bundled inventory");
            var entries=Json.parse(new String(in.readAllBytes(),UTF_8)).list();
            for(Json entry:entries){
                if(!CATEGORIES.contains(entry.str("category")) ||
                    !(entry.str("external").isEmpty()
                        ? entry.str("url").matches("https://modrinth[.]com/mod/[a-zA-Z0-9_-]+")
                        : RELEASES.containsKey(id(entry))&&releaseUrl(entry.str("url"))) ||
                    EXCLUDED_PROJECTS.contains(id(entry)))
                    throw skip("Unexpected project in bundled inventory");
            }
            return entries;
        }
    }
    Map<String,FileSpec> files=new LinkedHashMap<>();
    Map<String,String> failed=new LinkedHashMap<>();
    final Set<String> pinnedSelections=new HashSet<>();
    private final Map<String,Set<String>> roots=new TreeMap<>();
    private final Set<String> conflictingPins=new HashSet<>();
    private final Set<String> dependencyOnly=new HashSet<>();
    final Set<String> policyFailures=new HashSet<>();
    boolean tryPolicyFallback(FileSpec file,String reason){return false;}
    private void conflict(String id,String pin){
        conflictingPins.add(id);
        reject(files.get(id),"Conflicting exact selection "+id+" "+pin);
    }
    void add(String id,String pin){
        // Resolve only after all roots have been collected.
        roots.computeIfAbsent(id,k->new TreeSet<>()).add(pin);
    }
    // Replay canonical roots in a stable order before staging. A valid
    // explicit pin takes precedence over an unpinned request for the same ID.
    void settleSelections(){
        if(roots.isEmpty())return;
        var requests=new TreeMap<String,Set<String>>();
        files.values().forEach(this::invalidateSelection);
        files.clear();failed.clear();pinnedSelections.clear();dependencyOnly.clear();
        conflictingPins.clear();policyFailures.clear();deferred.clear();
        for(var root:roots.entrySet()){
            String id=root.getKey();
            try{
                checkProject(id);
                String key=RELEASES.containsKey(id)||entry(id).value()!=null?id:canonical(id);
                requests.computeIfAbsent(key,k->new TreeSet<>()).addAll(root.getValue());
            }catch(IOException|RuntimeException ex){
                failed.put(id,ex.toString());
                if(ex instanceof PolicyBlocked)policyFailures.add(id);
            }
        }
        for(var entry:requests.entrySet()){
            var pins=entry.getValue();
            pins.remove("");
            if(pins.size()>1){
                conflictingPins.add(entry.getKey());
                failed.put(entry.getKey(),"Conflicting exact selections "+pins);
            }
        }
        for(var entry:requests.entrySet())if(entry.getValue().size()==1)
            select(entry.getKey(),entry.getValue().iterator().next(),false);
        int done=0;
        for(var entry:requests.entrySet()){
            if(entry.getValue().isEmpty())select(entry.getKey(),"",false);
            done++;
            if(progress!=null&&requests.size()>16&&(done%16==0||done==requests.size()))
                progress.accept("Resolved release requests   "+done+" / "+requests.size());
        }
    }
    // Remember candidates deferred solely because an earlier root requested
    // another exact version. A failed payload can remove that constraint.
    private final Map<String,Set<String>> deferred=new HashMap<>();
    boolean replayOrphanPins(){
        if(roots.isEmpty())return false;
        var required=new HashSet<String>();
        roots.forEach((id,pins)->{if(pins.stream().anyMatch(p->!p.isEmpty()))required.add(aliases.getOrDefault(id,id));});
        for(var file:files.values())for(var need:file.needs())if(!need.pin().isEmpty())required.add(need.id());
        var retry=new HashSet<String>();
        deferred.forEach((id,dependencies)->{
            if(dependencies.stream().anyMatch(dep->!required.contains(dep)))retry.add(id);
        });
        if(retry.isEmpty()&&files.keySet().stream().noneMatch(id->pinnedSelections.contains(id)&&!required.contains(id)))return false;
        var prior=new LinkedHashMap<>(failed);
        roots.keySet().removeIf(raw->{
            String id=aliases.getOrDefault(raw,raw);
            return !files.containsKey(id)&&!retry.contains(id);
        });
        if(roots.isEmpty())return false;
        settleSelections();
        prior.forEach((id,reason)->{if(!files.containsKey(id))failed.putIfAbsent(id,reason);});
        return true;
    }
    void invalidateSelection(FileSpec previous){}
    void addDependency(Need need){select(need.id,need.pin,true);}
    private void select(String id,String pin,boolean dependency){
        try{
            checkProject(id);
            String key=aliases.getOrDefault(id,id);
            if(!pin.isEmpty()&&!files.isEmpty()&&!files.containsKey(key)&&!aliases.containsKey(id)&&
                !RELEASES.containsKey(id)&&entry(id).value()==null)key=canonical(id);
            if(conflictingPins.contains(key))throw skip("Conflicting exact selection "+key);
            if(files.containsKey(key)){
                if(!pin.isEmpty()&&!pin.equals(files.get(key).version)){
                    if(pinnedSelections.contains(key)){conflict(key,pin);return;}
                    FileSpec exact=resolve(key,pin);
                    if(!key.equals(exact.id)||!pin.equals(exact.version))throw skip("Exact selection mismatch");
                    checkRequirements(exact.needs);
                    invalidateSelection(files.get(key));
                    files.put(key,exact);
                    pinnedSelections.add(key);
                    if(!dependency)dependencyOnly.remove(key);
                    for(Need need:exact.needs)addDependency(need);
                    return;
                }
                if(!dependency)dependencyOnly.remove(key);
                if(!pin.isEmpty())pinnedSelections.add(key);
                return;
            }
            var f=resolve(id,pin);
            checkProject(f.id);
            if(conflictingPins.contains(f.id))throw skip("Conflicting exact selection "+f.id);
            if(files.containsKey(f.id)){
                if(!dependency)dependencyOnly.remove(f.id);
                if(!pin.isEmpty()&&!pin.equals(files.get(f.id).version))conflict(f.id,pin);
                else if(!pin.isEmpty())pinnedSelections.add(f.id);
                return;
            }
            checkRequirements(f.needs);
            if(!pin.isEmpty())pinnedSelections.add(f.id);
            failed.remove(id);failed.remove(f.id);
            policyFailures.remove(f.id);
            if(dependency)dependencyOnly.add(f.id);
            else dependencyOnly.remove(f.id);
            files.putIfAbsent(f.id,f);
            for(var dep:f.needs)addDependency(dep);
        }catch(Exception e){
            if(e instanceof PolicyBlocked)policyFailures.add(id);
            failed.put(id,e instanceof FileNotFoundException?"No upstream metadata at "+e.getMessage():e.toString());
        }
    }
    void prune(){
        for(var f:List.copyOf(files.values())){
            try{checkProject(f.id);checkRequirements(f.needs);}
            catch(IOException ex){reject(f,ex.getMessage());}
        }
        for(var f:List.copyOf(files.values()))for(var n:f.conflicts){
            var other=files.get(n.id);
            if(other!=null&&(n.pin.isEmpty()||other.version.equals(n.pin)))reject(f,"Incompatible with "+other.name);
        }
        boolean changed;
        do{
            changed=false;
            sweep: for(var f:List.copyOf(files.values()))for(var n:f.needs){
                var other=files.get(n.id);
                if(other==null||(!n.pin.isEmpty()&&!other.version.equals(n.pin))){
                    String cause=failed.get(n.id);
                    String reason="Missing dependency "+n.id+" "+n.pin+(cause==null?"":" ("+cause+")");
                    changed=true;
                    if(other==null&&policyFailures.contains(n.id)){
                        if(tryPolicyFallback(f,reason))break sweep;
                        policyFailures.add(f.id);
                    }
                    reject(f,reason);break;
                }
            }
        }while(changed);
        // A rejected or superseded release must not leave its otherwise
        // unselected libraries in the install plan, including dependency cycles.
        Set<String> live=new HashSet<>(files.keySet());
        live.removeAll(dependencyOnly);
        var queue=new ArrayDeque<>(live);
        while(!queue.isEmpty())for(Need dep:files.get(queue.remove()).needs)
            if(files.containsKey(dep.id)&&live.add(dep.id))queue.add(dep.id);
        for(FileSpec file:List.copyOf(files.values()))if(!live.contains(file.id))
            reject(file,"No remaining selection requires this dependency");
    }
    void reject(FileSpec f,String reason){files.remove(f.id);failed.put(f.id,reason);}
}
